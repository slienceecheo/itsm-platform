package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 管理后台 - ITSM 工单报表：按处理人排行 Response VO
 *
 * 口径：按工单的 {@code assignee_id}（分派写入的处理人）分组计数，未分配（assignee_id 为空）的工单不计入。
 */
@Schema(description = "管理后台 - 工单报表按处理人排行 Response VO")
@Data
public class TicketAssigneeRankRespVO {

    @Schema(description = "处理人编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "102")
    private Long assigneeId;

    @Schema(description = "处理人昵称（经 AdminUserApi 拼接，用户不存在时为空）", example = "张三")
    private String assigneeNickname;

    @Schema(description = "处理工单数量", requiredMode = Schema.RequiredMode.REQUIRED, example = "8")
    private Long count;

}
