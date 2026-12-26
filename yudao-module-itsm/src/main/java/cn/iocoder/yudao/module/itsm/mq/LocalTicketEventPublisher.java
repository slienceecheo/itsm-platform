package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 本地事件发布器（默认）：{@code gateway.itsm.mq.mode=local}
 *
 * 用 Spring 自己的 {@code ApplicationEventPublisher}，由 {@link TicketEventListener} 的
 * {@code @EventListener} 同步消费，零外部依赖（设计文档 §4.2：关闭 MQ 时的兜底实现）。
 *
 * 同步语义：事件在发布线程、同一事务内被消费。消费者要按 ticketId 读库拿最新状态，
 * 所以调用方统一用 {@link #publishAfterCommit(TicketEvent)} 延迟到提交后（见接口注释）。
 *
 * 注意：本类不能加 {@code @ConditionalOnClass} 之类需要额外依赖的条件，只按属性装配。
 *
 * （类注释保留：本地事件发布器只依赖 Spring 核心，不依赖 starter-mq / amqp）
 */
@Component
@ConditionalOnProperty(name = TicketMqModeEnum.PROPERTY_MQ_MODE,
        havingValue = TicketMqModeEnum.MODE_LOCAL, matchIfMissing = true)
@Slf4j
public class LocalTicketEventPublisher implements TicketEventPublisher {

    private final ApplicationEventPublisher applicationEventPublisher;

    public LocalTicketEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.applicationEventPublisher = applicationEventPublisher;
    }

    @Override
    public void publish(TicketEvent event) {
        if (event == null) {
            return;
        }
        try {
            applicationEventPublisher.publishEvent(event);
        } catch (Exception ex) {
            // 本地监听器是同步执行的：监听器内部的异常（通知、ES）必须被监听器自己吞掉；
            // 这里再兜一层，保证「事件旁路」不会反向让业务事务失败。
            log.error("[publish][本地工单事件({}) 发布失败]", event, ex);
        }
    }

}
