package cn.iocoder.yudao.module.itsm.mq;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * ITSM 工单事件发布器（设计文档 §6.6 的「可开关的 MQ」）
 *
 * 三种实现按 {@code gateway.itsm.mq.mode} 装配（默认 {@code local}）：
 * <ul>
 *     <li>{@code local}：{@link LocalTicketEventPublisher}，Spring {@code ApplicationEventPublisher}，同步、零外部依赖；</li>
 *     <li>{@code redis}：{@link RedisTicketEventPublisher}，基座 {@code RedisMQTemplate}（Redis Streams）；</li>
 *     <li>{@code rabbitmq}：{@link RabbitTicketEventPublisher}，基座 starter-mq 约定的 {@code RabbitTemplate}。</li>
 * </ul>
 *
 * 约定：**发布是旁路**。实现类必须自己吞掉发送异常（只记录日志），不能因为 MQ 不可用
 * 让「建单 / 分派 / 退回」失败——通知丢一条可以补，工单写不进去是事故。
 */
public interface TicketEventPublisher {

    /**
     * 发布一条工单事件（立即发送）
     *
     * @param event 事件（不允许为 null）
     */
    void publish(TicketEvent event);

    /**
     * 发布一条工单事件（有事务时延迟到 **事务提交后** 再发）
     *
     * 为什么需要它：事件消费者会「按 ticketId 重新读库」拿最新状态。如果在事务里立即发送：
     * <ul>
     *     <li>{@code local} 模式：监听器在同一事务/同线程内同步执行，能读到未提交数据，行为正确；</li>
     *     <li>{@code redis} / {@code rabbitmq} 模式：消费者是另一个线程，可能读到提交前的旧数据——
     *         例如分派事件里 assignee 还是 null，通知就发不出去。</li>
     * </ul>
     * 统一「提交后再发」后，三种模式语义一致；没有事务时（如 SLA 扫描之外的手工调用）立即发送。
     *
     * @param event 事件（不允许为 null）
     */
    default void publishAfterCommit(TicketEvent event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            publish(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

            @Override
            public void afterCommit() {
                publish(event);
            }

        });
    }

}
