package cn.iocoder.yudao.module.itsm.service.notify;

import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;

/**
 * ITSM 工单通知 Service（设计文档 §6.6：通知渠道用基座站内信，不自研通知模型）
 *
 * 四个模板编码见 {@link cn.iocoder.yudao.module.itsm.enums.TicketNotifyTemplateEnum}：
 * <ul>
 *     <li>{@code itsm_ticket_assigned}：工单被分派 → {@link #notifyTicketAssigned(TicketDO)}；</li>
 *     <li>{@code itsm_ticket_rejected}：工单被退回 → {@link #notifyTicketRejected(TicketDO, String)}；</li>
 *     <li>{@code itsm_sla_warning} / {@code itsm_sla_overdue}：SLA 预警 / 超时 →
 *         由 {@link cn.iocoder.yudao.module.itsm.service.sla.SlaNotifierImpl} 发送（接收人需要
 *         「处理人 + 部门负责人 / 提交人 + 部门负责人」的解析，已在 Task 6 实现并单测覆盖）。</li>
 * </ul>
 *
 * 为什么 SLA 不在这里再包一层：SlaNotifierImpl 已经是「解析接收人 + 逐个发送 + 吞异常」的完整实现，
 * 若再由本类发送会造成同一事件两条通知（或需要改它的既有测试）。两个入口共用
 * {@link cn.iocoder.yudao.module.itsm.enums.TicketNotifyTemplateEnum} 的模板编码，不会出现字符串漂移。
 *
 * 约定：**发送失败只记录日志，不向调用方抛异常**（站内信模板未初始化、接收人不存在、
 * 基座通知服务异常都不能让「分派 / 退回」失败或者让 MQ 消息反复重投）。
 */
public interface TicketNotifyService {

    /**
     * 通知工单被分派：发给处理人（{@code assigneeId}）
     *
     * @param ticket 工单（应已写入 assigneeId）
     */
    void notifyTicketAssigned(TicketDO ticket);

    /**
     * 通知工单被退回（无退回原因）：发给「需要重新处理的人」——
     * 验收驳回（已回到处理中）发给处理人；处理人退回分派节点（处理人已清空）发给提交人
     *
     * @param ticket 工单
     */
    default void notifyTicketRejected(TicketDO ticket) {
        notifyTicketRejected(ticket, null);
    }

    /**
     * 通知工单被退回：发给「需要重新处理的人」——
     * 验收驳回（已回到处理中）发给处理人；处理人退回分派节点（处理人已清空）发给提交人
     *
     * 说明：实施文档 §7.3 的模板表写「工单被退回 → 提交人」，这里的接收人规则是**有意偏离**
     * （Task 8 评审 ruling「keep the assignee」）：验收驳回时提交人就是刚点驳回的人，真正要返工的是处理人。
     *
     * @param ticket 工单
     * @param reason 退回原因（可空）
     */
    void notifyTicketRejected(TicketDO ticket, String reason);

}
