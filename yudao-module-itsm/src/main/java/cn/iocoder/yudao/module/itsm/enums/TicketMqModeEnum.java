package cn.iocoder.yudao.module.itsm.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * ITSM 工单事件 MQ 模式枚举
 *
 * 对应设计文档 §4.2 / §6.6 的开关：`gateway.itsm.mq.mode`
 * <ul>
 *     <li>{@link #LOCAL}（默认）：Spring {@code ApplicationEventPublisher} + {@code @EventListener}，零外部依赖；</li>
 *     <li>{@link #REDIS}：基座 {@code RedisMQTemplate} 的 Redis Streams（消费者组 + pending 重发）；</li>
 *     <li>{@link #RABBITMQ}：基座 starter-mq 约定的 RabbitMQ（{@code RabbitTemplate} + {@code @RabbitListener}）。</li>
 * </ul>
 *
 * 注意：{@link #PROPERTY_MQ_MODE}、{@link #MODE_LOCAL} 等是编译期常量，可直接用于 {@code @ConditionalOnProperty}
 * 注解，避免「注解里一份字符串、校验里又一份」漂移（与 {@link TicketSearchModeEnum} 的写法保持一致）。
 */
@Getter
@AllArgsConstructor
public enum TicketMqModeEnum {

    LOCAL("local"),
    REDIS("redis"),
    RABBITMQ("rabbitmq");

    /**
     * 工单事件 MQ 模式的配置项
     */
    public static final String PROPERTY_MQ_MODE = "gateway.itsm.mq.mode";
    /**
     * 默认模式：local（Spring 本地事件，同步、零外部依赖）
     */
    public static final String MODE_LOCAL = "local";
    public static final String MODE_REDIS = "redis";
    public static final String MODE_RABBITMQ = "rabbitmq";

    /**
     * 模式值（配置项里的字符串）
     */
    private final String mode;

    /**
     * 按配置值查找枚举
     *
     * @param mode 配置值
     * @return 枚举；配置值不合法时返回 null（由调用方抛出带提示的异常，避免启动时只有 NPE）
     */
    public static TicketMqModeEnum findByMode(String mode) {
        for (TicketMqModeEnum value : values()) {
            if (value.mode.equals(mode)) {
                return value;
            }
        }
        return null;
    }

}
