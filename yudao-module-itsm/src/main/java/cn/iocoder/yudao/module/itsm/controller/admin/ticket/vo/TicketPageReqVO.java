package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.validation.InEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

import static cn.iocoder.yudao.framework.common.util.date.DateUtils.FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND;

@Schema(description = "管理后台 - 工单分页 Request VO")
@Data
public class TicketPageReqVO extends PageParam {

    @Schema(description = "状态，参见 TicketStatusEnum 枚举", example = "0")
    @InEnum(value = TicketStatusEnum.class, message = "状态必须是 {value}")
    private Integer status;

    @Schema(description = "优先级，参见 TicketPriorityEnum 枚举", example = "2")
    @InEnum(value = TicketPriorityEnum.class, message = "优先级必须是 {value}")
    private Integer priority;

    @Schema(description = "关键词，模糊匹配标题或内容", example = "登录")
    private String keyword;

    @Schema(description = "创建时间范围", example = "[\"2026-12-01 00:00:00\", \"2026-12-26 23:59:59\"]")
    @DateTimeFormat(pattern = FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND)
    @Size(min = 2, max = 2, message = "创建时间范围格式不正确")
    private LocalDateTime[] createTime;

}
