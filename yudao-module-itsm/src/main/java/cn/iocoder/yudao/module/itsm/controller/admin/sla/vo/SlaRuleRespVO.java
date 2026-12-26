package cn.iocoder.yudao.module.itsm.controller.admin.sla.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Schema(description = "管理后台 - SLA 规则 Response VO")
@Data
public class SlaRuleRespVO {

    @Schema(description = "规则编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1024")
    private Long id;

    @Schema(description = "分类编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "1024")
    private Long categoryId;

    @Schema(description = "优先级，参见 TicketPriorityEnum 枚举", requiredMode = Schema.RequiredMode.REQUIRED, example = "2")
    private Integer priority;

    @Schema(description = "解决时限（分钟）", requiredMode = Schema.RequiredMode.REQUIRED, example = "240")
    private Integer durationMinutes;

    @Schema(description = "预警提前量（分钟）", requiredMode = Schema.RequiredMode.REQUIRED, example = "30")
    private Integer warnMinutesBefore;

    @Schema(description = "创建时间", requiredMode = Schema.RequiredMode.REQUIRED)
    private LocalDateTime createTime;

}
