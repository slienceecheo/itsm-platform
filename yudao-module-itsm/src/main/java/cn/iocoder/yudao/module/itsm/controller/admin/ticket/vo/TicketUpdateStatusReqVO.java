package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import cn.iocoder.yudao.framework.common.validation.InEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Schema(description = "管理后台 - 工单状态更新 Request VO")
@Data
public class TicketUpdateStatusReqVO {

    @Schema(description = "工单编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1024")
    @NotNull(message = "工单编号不能为空")
    private Long id;

    @Schema(description = "原状态，参见 TicketStatusEnum 枚举（CAS 比较值）", requiredMode = Schema.RequiredMode.REQUIRED, example = "1")
    @NotNull(message = "原状态不能为空")
    @InEnum(value = TicketStatusEnum.class, message = "原状态必须是 {value}")
    private Integer from;

    @Schema(description = "新状态，参见 TicketStatusEnum 枚举", requiredMode = Schema.RequiredMode.REQUIRED, example = "2")
    @NotNull(message = "新状态不能为空")
    @InEnum(value = TicketStatusEnum.class, message = "新状态必须是 {value}")
    private Integer to;

}
