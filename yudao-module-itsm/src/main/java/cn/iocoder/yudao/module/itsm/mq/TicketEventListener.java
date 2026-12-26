package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 本地工单事件监听器：{@code gateway.itsm.mq.mode=local}（默认）
 *
 * 用 Spring 自己的 {@link EventListener} 消费 {@link LocalTicketEventPublisher} 发布的 {@link TicketEvent}，
 * 同步执行（与设计文档 §4.2 的「关闭 MQ 时：ApplicationEventPublisher + @EventListener」一致）。
 *
 * 只注册在 local 模式：redis / rabbitmq 模式下由各自的消费者
 * （{@link TicketEventRedisStreamListener} / {@link TicketRabbitEventListener}）消费，避免同一事件被消费两次。
 *
 * 异常处理：{@link TicketEventProcessor} 内部已对通知与索引各自吞异常；这里再兜一层，
 * 保证本地监听器的任何异常都不会反向让发布方的业务事务失败。
 */
@Component
@ConditionalOnProperty(name = TicketMqModeEnum.PROPERTY_MQ_MODE,
        havingValue = TicketMqModeEnum.MODE_LOCAL, matchIfMissing = true)
@Slf4j
public class TicketEventListener {

    private final TicketEventProcessor ticketEventProcessor;

    public TicketEventListener(TicketEventProcessor ticketEventProcessor) {
        this.ticketEventProcessor = ticketEventProcessor;
    }

    @EventListener
    public void onTicketEvent(TicketEvent event) {
        try {
            ticketEventProcessor.process(event);
        } catch (Exception ex) {
            log.error("[onTicketEvent][本地消费工单事件({}) 失败]", event, ex);
        }
    }

}
