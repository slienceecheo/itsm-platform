package cn.iocoder.yudao.module.itsm.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * ITSM 站内信模板编码（设计文档 §6.6：四个模板，用 {@code templateCode} 区分事件）
 *
 * 模板本身存在基座的 {@code system_notify_template} 表里（Task 12 负责 SQL），
 * 这里只维护「编码」这一个事实来源，避免 {@link SlaNotifyLevelEnum} 与工单通知各写一份字符串。
 *
 * 注意：模板的 {@code params} 列必须与此处 Service 实际传入的参数对得上——
 * 基座 {@code NotifySendServiceImpl#validateTemplateParams} 会校验模板声明的参数一个都不能缺。
 */
@Getter
@AllArgsConstructor
public enum TicketNotifyTemplateEnum {

    /**
     * 工单被分派 → 通知处理人
     *
     * 参数：ticketId / ticketNo / title / priority / priorityName
     */
    TICKET_ASSIGNED("itsm_ticket_assigned"),
    /**
     * 工单被退回 → 通知需要重新处理的人
     *
     * 参数：ticketId / ticketNo / title / priority / priorityName / reason
     */
    TICKET_REJECTED("itsm_ticket_rejected"),
    /**
     * SLA 即将超时 → 通知处理人 + 部门负责人
     *
     * 参数：ticketId / ticketNo / title / priority / slaDueTime / level
     */
    SLA_WARNING("itsm_sla_warning"),
    /**
     * SLA 已超时 → 通知处理人 + 部门负责人
     *
     * 参数：ticketId / ticketNo / title / priority / slaDueTime / level
     */
    SLA_OVERDUE("itsm_sla_overdue");

    /**
     * 站内信模板编码（{@code system_notify_template.code}）
     */
    private final String code;

}
