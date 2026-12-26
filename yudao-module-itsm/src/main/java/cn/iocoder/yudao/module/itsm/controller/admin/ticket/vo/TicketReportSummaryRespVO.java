package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 管理后台 - ITSM 工单报表汇总 Response VO（实施文档 §8.1 五个指标）
 *
 * 对应 {@code GET /itsm/ticket/report/summary} 的返回值，一次调用返回全部指标。
 */
@Schema(description = "管理后台 - 工单报表汇总 Response VO")
@Data
public class TicketReportSummaryRespVO {

    @Schema(description = "工单总量", requiredMode = Schema.RequiredMode.REQUIRED, example = "120")
    private Long totalCount;

    @Schema(description = "按状态分布：固定按 TicketStatusEnum 顺序（0 新建 → 4 已关闭）返回 5 行，数量为 0 的状态也返回",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private List<TicketCountRespVO> statusCounts;

    @Schema(description = "按分类分布：按数量倒序，含「未分类」（groupId 为空）分组；分类名经 itsm_ticket_category 左连接拼接",
            requiredMode = Schema.RequiredMode.REQUIRED)
    private List<TicketCountRespVO> categoryCounts;

    @Schema(description = "平均处理时长（分钟）：有解决时间（resolved_time 非空）的工单，resolved_time - create_time 的平均值；"
            + "按秒求差后平均再换算分钟；无已解决工单时为 0", requiredMode = Schema.RequiredMode.REQUIRED, example = "45.5")
    private Double avgResolveMinutes;

    @Schema(description = "SLA 达成率（0~1）：分母 = 已关闭（status=4）且有 SLA（sla_due_time 非空）的工单数，"
            + "分子 = 其中 resolved_time <= sla_due_time 的工单数（SLA 按解决停表，设计文档 §6.4）；分母为 0 时为 0",
            requiredMode = Schema.RequiredMode.REQUIRED, example = "0.85")
    private Double slaAchieveRate;

    @Schema(description = "按处理人排行：按处理工单数倒序取前 10，未分配的工单不计入", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<TicketAssigneeRankRespVO> assigneeRanks;

}
