package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Schema(description = "管理后台 - 工单流转（处理完成 / 接单 / 验收通过）Request VO")
@Data
public class TicketTaskReqVO {

    @Schema(description = "工单编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1024")
    @NotNull(message = "工单编号不能为空")
    private Long id;

}
