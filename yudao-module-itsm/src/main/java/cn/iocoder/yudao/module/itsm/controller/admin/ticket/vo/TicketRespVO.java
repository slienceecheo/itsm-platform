package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Schema(description = "管理后台 - 工单 Response VO")
@Data
public class TicketRespVO {

    @Schema(description = "工单编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1024")
    private Long id;

    @Schema(description = "工单号", requiredMode = Schema.RequiredMode.REQUIRED, example = "T202612260001")
    private String ticketNo;

    @Schema(description = "标题", requiredMode = Schema.RequiredMode.REQUIRED, example = "登录失败")
    private String title;

    @Schema(description = "描述", example = "无法登录系统，提示账号密码错误")
    private String content;

    @Schema(description = "分类编号", example = "1024")
    private Long categoryId;

    @Schema(description = "优先级，参见 TicketPriorityEnum 枚举", requiredMode = Schema.RequiredMode.REQUIRED, example = "2")
    private Integer priority;

    @Schema(description = "状态，参见 TicketStatusEnum 枚举", requiredMode = Schema.RequiredMode.REQUIRED, example = "0")
    private Integer status;

    @Schema(description = "提交人编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1")
    private Long reporterId;

    @Schema(description = "提交人部门编号", example = "100")
    private Long reporterDeptId;

    @Schema(description = "处理人编号", example = "2048")
    private Long assigneeId;

    @Schema(description = "Flowable 流程实例编号", example = "b3c2e1f0-1234-5678-9abc-def012345678")
    private String processInstanceId;

    @Schema(description = "应完成时间（SLA 截止时间）")
    private LocalDateTime slaDueTime;

    @Schema(description = "SLA 状态：0 正常 / 1 即将超时 / 2 已超时", requiredMode = Schema.RequiredMode.REQUIRED, example = "0")
    private Integer slaStatus;

    @Schema(description = "接单时间")
    private LocalDateTime acceptedTime;

    @Schema(description = "解决时间")
    private LocalDateTime resolvedTime;

    @Schema(description = "关闭时间")
    private LocalDateTime closedTime;

    @Schema(description = "创建时间", requiredMode = Schema.RequiredMode.REQUIRED)
    private LocalDateTime createTime;

}
