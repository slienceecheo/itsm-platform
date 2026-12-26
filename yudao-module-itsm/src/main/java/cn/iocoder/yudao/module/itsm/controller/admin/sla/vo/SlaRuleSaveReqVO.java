package cn.iocoder.yudao.module.itsm.controller.admin.sla.vo;

import cn.iocoder.yudao.framework.common.validation.InEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Schema(description = "管理后台 - SLA 规则新增/修改 Request VO")
@Data
public class SlaRuleSaveReqVO {

    @Schema(description = "规则编号（修改时必填）", example = "1024")
    private Long id;

    @Schema(description = "分类编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1024")
    @NotNull(message = "分类编号不能为空")
    private Long categoryId;

    @Schema(description = "优先级，参见 TicketPriorityEnum 枚举", requiredMode = Schema.RequiredMode.REQUIRED, example = "2")
    @NotNull(message = "优先级不能为空")
    @InEnum(value = TicketPriorityEnum.class, message = "优先级必须是 {value}")
    private Integer priority;

    @Schema(description = "解决时限（分钟），建单后多少分钟内应解决", requiredMode = Schema.RequiredMode.REQUIRED, example = "240")
    @NotNull(message = "解决时限不能为空")
    @Min(value = 1, message = "解决时限必须大于 0 分钟")
    @Max(value = 525600, message = "解决时限不能超过 525600 分钟（1 年）")
    private Integer durationMinutes;

    @Schema(description = "预警提前量（分钟），到期前多少分钟标记即将超时", requiredMode = Schema.RequiredMode.REQUIRED, example = "30")
    @NotNull(message = "预警提前量不能为空")
    @Min(value = 0, message = "预警提前量不能小于 0 分钟")
    @Max(value = 525600, message = "预警提前量不能超过 525600 分钟（1 年）")
    private Integer warnMinutesBefore;

}
