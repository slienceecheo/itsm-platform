package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * ITSM 工单事件（设计文档 §6.5 / §6.6）
 *
 * 只携带「发生了什么 + 哪张工单」，**不携带工单快照**：消费者处理时按 {@link #ticketId} 重新读库，
 * 拿到的是当时最新数据（状态投影、处理人、SLA 状态都是最新的），避免「事件里是旧快照，
 * 通知内容与工单详情不一致」。
 *
 * 本类是**传输无关**的纯 POJO：local 模式直接作为 Spring 事件发布，redis 模式包进
 * {@link RedisTicketEventPublisher.TicketEventRedisMessage}，rabbitmq 模式由 Jackson 序列化。
 * 这样领域事件不会绑死在某一种 MQ 上。
 */
@Data
@NoArgsConstructor
public class TicketEvent {

    /**
     * 事件类型
     */
    private TicketEventTypeEnum type;
    /**
     * 工单编号
     */
    private Long ticketId;
    /**
     * 租户编号
     *
     * Redis / RabbitMQ 的租户上下文由基座拦截器通过消息头恢复；local 模式没有消息头，
     * 统一用这个字段兜底，消费者侧三种模式行为一致。
     */
    private Long tenantId;
    /**
     * 退回原因（仅 {@link TicketEventTypeEnum#TICKET_REJECTED} 有值）
     */
    private String reason;

    /**
     * 构建工单事件
     *
     * 租户优先取工单上的 {@code tenantId}（插入后由基座 MetaObjectHandler 回填），
     * 取不到再退回当前租户上下文——保证「同一事务内插入后立刻发事件」也能带上租户。
     *
     * @param type   事件类型
     * @param ticket 工单
     * @param reason 退回原因（可空）
     * @return 事件
     */
    public static TicketEvent of(TicketEventTypeEnum type, TicketDO ticket, String reason) {
        TicketEvent event = new TicketEvent();
        event.setType(type);
        event.setTicketId(ticket != null ? ticket.getId() : null);
        event.setTenantId(resolveTenantId(ticket));
        event.setReason(reason);
        return event;
    }

    /**
     * 构建「按工单编号」的事件（删除等场景没有 DO 实体）
     *
     * @param type     事件类型
     * @param ticketId 工单编号
     * @param tenantId 租户编号
     * @return 事件
     */
    public static TicketEvent of(TicketEventTypeEnum type, Long ticketId, Long tenantId) {
        TicketEvent event = new TicketEvent();
        event.setType(type);
        event.setTicketId(ticketId);
        event.setTenantId(tenantId);
        return event;
    }

    private static Long resolveTenantId(TicketDO ticket) {
        if (ticket != null && ticket.getTenantId() != null) {
            return ticket.getTenantId();
        }
        return TenantContextHolder.getTenantId();
    }

}
