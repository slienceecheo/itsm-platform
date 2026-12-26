package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * RabbitMQ 事件发布器：{@code gateway.itsm.mq.mode=rabbitmq}
 *
 * 用基座 starter-mq 约定的 {@code RabbitTemplate} 往 topic exchange {@link #EXCHANGE}
 * 发送 {@link TicketEvent}（routing key = {@link #ROUTING_KEY}）。
 *
 * 为什么显式发 JSON 字节，而不是 {@code convertAndSend(exchange, key, event)}：
 * 基座的 {@code Jackson2JsonMessageConverter} 默认用 {@code DefaultJackson2JavaTypeMapper}，
 * 发送时会写 {@code __TypeId__} 头，消费时只信任 {@code java.util} / {@code java.lang} 两个包，
 * 于是 {@code cn.iocoder.yudao.module.itsm.mq.TicketEvent} 会被判为「不受信任的类」而反序列化失败。
 * 这里统一 `content_type=application/json` + UTF-8 字节，消费端用同一个 {@link JsonUtils} 解析，
 * 既不依赖服务端 `trusted.packages` 配置，也和 Redis 分支的序列化方式保持一致。
 *
 * 租户：基座 {@code TenantRabbitMQMessagePostProcessor} 会在发送前把租户写入消息头
 * {@code tenant-id}；消费侧由基座改造过的 {@code InvocableHandlerMethod} 从消息头恢复租户上下文。
 *
 * rabbitmq 分支说明（设计文档 §6.10）：没有真实 RabbitMQ 容器，代码完整 + Mock 单测，
 * 未与真实 broker 联调。{@code spring-boot-starter-amqp} 只是本模块依赖，默认 local 模式下
 * {@code CachingConnectionFactory} 是懒连接，启动不会连 broker（见 {@code RabbitAutoConfigurationLocalModeTest}）。
 */
@Component
@ConditionalOnProperty(name = TicketMqModeEnum.PROPERTY_MQ_MODE, havingValue = TicketMqModeEnum.MODE_RABBITMQ)
@Slf4j
public class RabbitTicketEventPublisher implements TicketEventPublisher {

    /**
     * 工单事件 topic exchange 名称
     */
    public static final String EXCHANGE = "itsm.ticket.exchange";
    /**
     * 工单事件 routing key（消费队列按它绑定）
     */
    public static final String ROUTING_KEY = "itsm.ticket.event";

    private final RabbitTemplate rabbitTemplate;

    public RabbitTicketEventPublisher(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    @Override
    public void publish(TicketEvent event) {
        if (event == null) {
            return;
        }
        try {
            Message message = MessageBuilder.withBody(JsonUtils.toJsonByte(event))
                    .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                    .setContentEncoding(StandardCharsets.UTF_8.name())
                    .build();
            rabbitTemplate.send(EXCHANGE, ROUTING_KEY, message);
        } catch (Exception ex) {
            // 发布是旁路：broker 不可用不能拖垮工单写入；全量同步 / 日志补偿兜底
            log.error("[publish][RabbitMQ 工单事件({}) 发送失败]", event, ex);
        }
    }

}
