package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Schema(description = "管理后台 - 工单分派 Request VO")
@Data
public class TicketAssignReqVO {

    @Schema(description = "工单编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1024")
    @NotNull(message = "工单编号不能为空")
    private Long id;

    @Schema(description = "处理人编号（被分派人）", requiredMode = Schema.RequiredMode.REQUIRED, example = "2048")
    @NotNull(message = "处理人编号不能为空")
    private Long assigneeId;

}
