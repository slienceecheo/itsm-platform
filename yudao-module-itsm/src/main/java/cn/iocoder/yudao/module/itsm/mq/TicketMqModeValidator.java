package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * ITSM 工单事件 MQ 模式启动校验（对应设计文档 §4.2 / §6.6 / §6.10）
 *
 * 与 {@code TicketSearchModeValidator} 同一套模式：
 * <ol>
 *     <li>配置值合法性：{@code gateway.itsm.mq.mode} 只能是 {@code local} / {@code redis} / {@code rabbitmq}；
 *         配成其它值（如 {@code kafka}）时三个 {@code TicketEventPublisher} 实现都不会装配，
 *         这里在启动阶段直接抛异常并给出明确提示，而不是等第一次分派才报 NoSuchBeanDefinition；</li>
 *     <li>装配完整性：合法模式下必须装配一个 {@link TicketEventPublisher}。
 *         redis / rabbitmq 模式缺少依赖时，容器创建发布器 Bean 本身会抛
 *         {@code UnsatisfiedDependencyException}（提示缺少 RedisMQTemplate / RabbitTemplate），
 *         比「没装发布器」更直接；</li>
 *     <li>rabbitmq fail fast：模式为 {@code rabbitmq} 且发布器装配成功时，用 {@code RabbitTemplate}
 *         探测 broker 连通性，连不上直接启动失败，不静默降级到 local（与 ES 模式的口径一致）。</li>
 * </ol>
 *
 * 说明：redis 模式的「不可用」属于运行期故障（Redis 停掉时发送失败由发布器吞异常记日志、
 * 消费 pending 由基座 {@code RedisPendingMessageResendJob} 重投），因此不在启动期做 Redis 探活；
 * rabbitmq 的 {@code RabbitAutoConfiguration} 同样是懒连接，启动时不会自动连 broker，
 * 需要显式探测才能在「模式开了但 broker 没起」时 fail fast。
 */
@Configuration
@Slf4j
public class TicketMqModeValidator {

    private final Environment environment;

    public TicketMqModeValidator(Environment environment) {
        this.environment = environment;
        validateMode(environment);
    }

    /**
     * 校验配置值是否合法（构造期即校验，非法值让启动直接失败）
     *
     * 未配置（null）= 默认 local，合法；但「配置了键、值为空白」（如 `mode: ""`）不合法：
     * `@ConditionalOnProperty` 在键存在但值为空时**不会**落到 matchIfMissing，三个实现都不会装配
     * （或者只剩 matchIfMissing=true 的 local，与空白值语义不一致）；这里在构造期就给出明确提示。
     */
    static void validateMode(Environment environment) {
        String mode = environment.getProperty(TicketMqModeEnum.PROPERTY_MQ_MODE);
        if (mode == null) {
            return;
        }
        if (mode.isBlank()) {
            throw new IllegalStateException(String.format(
                    "配置项 %s 的值为空白 [%s]，不合法；请设置为 [%s] / [%s] / [%s]，或删除该配置项使用默认值 [%s]",
                    TicketMqModeEnum.PROPERTY_MQ_MODE, mode,
                    TicketMqModeEnum.MODE_LOCAL, TicketMqModeEnum.MODE_REDIS, TicketMqModeEnum.MODE_RABBITMQ,
                    TicketMqModeEnum.MODE_LOCAL));
        }
        TicketMqModeEnum modeEnum = TicketMqModeEnum.findByMode(mode.trim());
        if (modeEnum == null) {
            throw new IllegalStateException(String.format(
                    "配置项 %s 的值 [%s] 不合法，只能为 [%s] / [%s] / [%s]",
                    TicketMqModeEnum.PROPERTY_MQ_MODE, mode,
                    TicketMqModeEnum.MODE_LOCAL, TicketMqModeEnum.MODE_REDIS, TicketMqModeEnum.MODE_RABBITMQ));
        }
    }

    /**
     * 启动后校验装配完整性 + rabbitmq 连通性
     */
    @Bean
    public SmartInitializingSingleton ticketMqModeHealthCheck(ApplicationContext applicationContext) {
        return () -> {
            String raw = environment.getProperty(TicketMqModeEnum.PROPERTY_MQ_MODE);
            String mode = raw == null ? TicketMqModeEnum.MODE_LOCAL : raw.trim();
            TicketEventPublisher publisher;
            try {
                publisher = applicationContext.getBean(TicketEventPublisher.class);
            } catch (Exception ex) {
                throw new IllegalStateException(String.format(
                        "配置项 %s=%s，但未装配 TicketEventPublisher（检查对应依赖：redis 模式需要 RedisMQTemplate，rabbitmq 模式需要 RabbitTemplate）",
                        TicketMqModeEnum.PROPERTY_MQ_MODE, mode), ex);
            }
            if (TicketMqModeEnum.MODE_RABBITMQ.equals(mode) && publisher instanceof RabbitTicketEventPublisher) {
                checkRabbitReachable(applicationContext);
            }
        };
    }

    /**
     * 探测 RabbitMQ 是否可达：用 RabbitTemplate 执行一次回调（会从连接工厂取连接）
     */
    private static void checkRabbitReachable(ApplicationContext applicationContext) {
        Object rabbitTemplate = applicationContext.containsBean("rabbitTemplate")
                ? applicationContext.getBean("rabbitTemplate") : null;
        if (rabbitTemplate == null) {
            throw new IllegalStateException(String.format(
                    "配置项 %s=rabbitmq，但 Spring 容器中没有 RabbitTemplate Bean（检查 spring-boot-starter-amqp 依赖与 spring.rabbitmq.* 配置）",
                    TicketMqModeEnum.PROPERTY_MQ_MODE));
        }
        try {
            org.springframework.amqp.rabbit.core.RabbitTemplate template =
                    (org.springframework.amqp.rabbit.core.RabbitTemplate) rabbitTemplate;
            template.execute(channel -> Boolean.TRUE);
        } catch (Exception ex) {
            throw new IllegalStateException(String.format(
                    "配置项 %s=rabbitmq，但 RabbitMQ 不可达；请确认 spring.rabbitmq.* 配置且 RabbitMQ 已启动"
                            + "（设计文档 §6.10：rabbitmq 模式代码完整 + 单测，不静默降级到 local）",
                    TicketMqModeEnum.PROPERTY_MQ_MODE), ex);
        }
    }

}
