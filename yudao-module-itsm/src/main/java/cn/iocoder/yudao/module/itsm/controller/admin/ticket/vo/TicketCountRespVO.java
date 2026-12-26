package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 管理后台 - ITSM 工单报表：分组计数 Response VO
 *
 * 同时用于「按状态分布」（groupId = 状态值 0..4，groupName = 状态名，见 TicketStatusEnum）
 * 与「按分类分布」（groupId = 分类编号，groupName = 分类名，分类已被删除 / 跨租户 / 未分类时为空）。
 */
@Schema(description = "管理后台 - 工单报表分组计数 Response VO")
@Data
public class TicketCountRespVO {

    @Schema(description = "分组编号：状态分布时为状态值（0..4），分类分布时为分类编号（无分类时为空）", example = "4")
    private Long groupId;

    @Schema(description = "分组名称：状态名或分类名（分类不存在 / 已删除 / 未分类时为空）", example = "已关闭")
    private String groupName;

    @Schema(description = "工单数量", requiredMode = Schema.RequiredMode.REQUIRED, example = "12")
    private Long count;

}
