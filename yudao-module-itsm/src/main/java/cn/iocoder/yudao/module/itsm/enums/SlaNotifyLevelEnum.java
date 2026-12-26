package cn.iocoder.yudao.module.itsm.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * SLA 通知级别枚举
 *
 * level 用于 Redis「已通知」标记 key：{@code itsm:sla:notified:{ticketId}:{level}}（设计文档 §6.4）；
 * templateCode 对应基座站内信模板编码（设计文档 §6.6 约定的四个模板中的两个 SLA 模板），
 * 直接引用 {@link TicketNotifyTemplateEnum}，避免「模板编码」出现第二份字符串。
 */
@Getter
@AllArgsConstructor
public enum SlaNotifyLevelEnum {

    /**
     * 即将超时（sla_status = 1）
     */
    WARNING(SlaStatusEnum.WARNING, "warning", TicketNotifyTemplateEnum.SLA_WARNING.getCode()),
    /**
     * 已超时（sla_status = 2）
     */
    OVERDUE(SlaStatusEnum.OVERDUE, "overdue", TicketNotifyTemplateEnum.SLA_OVERDUE.getCode());

    /**
     * 对应的 SLA 状态
     */
    private final SlaStatusEnum slaStatus;
    /**
     * 级别标识（Redis 已通知标记 key 的后缀）
     */
    private final String level;
    /**
     * 站内信模板编码
     */
    private final String templateCode;

}
