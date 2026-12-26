package cn.iocoder.yudao.module.itsm.dal.mysql.dto;

import lombok.Data;

/**
 * ITSM 报表：SLA 达成统计（Mapper 聚合查询结果）
 *
 * 分母口径：已关闭（status = 4）且 {@code sla_due_time} 非空的工单数（{@code total}）；
 * 分子口径：其中 {@code resolved_time <= sla_due_time} 的工单数（{@code achieved}），
 * 即 SLA 按解决停表（设计文档 §6.4）。
 */
@Data
public class TicketReportSlaStatDTO {

    /**
     * 分母：有 SLA 的已关闭工单数
     */
    private Long total;
    /**
     * 分子：其中按 SLA 截止时间前解决的工单数
     */
    private Long achieved;

}
