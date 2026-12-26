package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import cn.iocoder.yudao.framework.common.validation.InEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Schema(description = "管理后台 - 工单创建 Request VO")
@Data
public class TicketCreateReqVO {

    @Schema(description = "标题", requiredMode = Schema.RequiredMode.REQUIRED, example = "登录失败")
    @NotEmpty(message = "标题不能为空")
    @Size(max = 255, message = "标题长度不能超过 255 个字符")
    private String title;

    @Schema(description = "描述", example = "无法登录系统，提示账号密码错误")
    private String content;

    @Schema(description = "分类编号", example = "1024")
    private Long categoryId;

    @Schema(description = "优先级，参见 TicketPriorityEnum 枚举", requiredMode = Schema.RequiredMode.REQUIRED, example = "2")
    @NotNull(message = "优先级不能为空")
    @InEnum(value = TicketPriorityEnum.class, message = "优先级必须是 {value}")
    private Integer priority;

    @Schema(description = "处理人编号（已废弃：创建时被忽略，不会落库；处理人只能通过 POST /itsm/ticket/assign 分派）", example = "2048", deprecated = true)
    private Long assigneeId;

}
