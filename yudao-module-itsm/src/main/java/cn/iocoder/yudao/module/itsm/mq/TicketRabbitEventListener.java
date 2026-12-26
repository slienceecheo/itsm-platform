package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.ExchangeTypes;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.Exchange;
import org.springframework.amqp.rabbit.annotation.Queue;
import org.springframework.amqp.rabbit.annotation.QueueBinding;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * RabbitMQ 工单事件消费者：{@code gateway.itsm.mq.mode=rabbitmq}
 *
 * {@code @RabbitListener} 声明并绑定持久化队列 {@link #QUEUE} 到
 * {@link RabbitTicketEventPublisher#EXCHANGE}（topic，routing key
 * {@link RabbitTicketEventPublisher#ROUTING_KEY}）。
 *
 * 消息体是 JSON 字节（{@code content_type=application/json}，见发布器注释为什么不走
 * {@code Jackson2JsonMessageConverter} 的 {@code __TypeId__} 机制），这里用 {@link JsonUtils} 解析成
 * {@link TicketEvent}；租户由基座 {@code InvocableHandlerMethod} 从消息头 {@code tenant-id} 恢复。
 *
 * 消费逻辑委托给 {@link TicketEventProcessor}，与 local / redis 三个入口共享同一套处理代码。
 *
 * 没有真实 RabbitMQ 容器：单测直接调用 {@link #onMessage(Message)} 验证解析与委托；
 * 容器声明 / ack / 重试由 Spring AMQP 保证（未联调，README 需说明）。
 */
@Component
@ConditionalOnClass(RabbitListener.class)
@ConditionalOnProperty(name = TicketMqModeEnum.PROPERTY_MQ_MODE, havingValue = TicketMqModeEnum.MODE_RABBITMQ)
@Slf4j
public class TicketRabbitEventListener {

    /**
     * 工单事件消费队列（持久化，集群内竞争消费）
     */
    public static final String QUEUE = "itsm.ticket.event.queue";

    private final TicketEventProcessor ticketEventProcessor;

    public TicketRabbitEventListener(TicketEventProcessor ticketEventProcessor) {
        this.ticketEventProcessor = ticketEventProcessor;
    }

    @RabbitListener(bindings = @QueueBinding(
            value = @Queue(name = QUEUE, durable = "true"),
            exchange = @Exchange(name = RabbitTicketEventPublisher.EXCHANGE, type = ExchangeTypes.TOPIC),
            key = RabbitTicketEventPublisher.ROUTING_KEY))
    public void onMessage(Message message) {
        if (message == null || message.getBody() == null || message.getBody().length == 0) {
            log.warn("[onMessage][收到空的 RabbitMQ 工单事件，跳过]");
            return;
        }
        TicketEvent event = JsonUtils.parseObject(new String(message.getBody(), StandardCharsets.UTF_8),
                TicketEvent.class);
        if (event == null) {
            log.warn("[onMessage][RabbitMQ 工单事件解析为空，跳过]");
            return;
        }
        ticketEventProcessor.process(event);
    }

}
