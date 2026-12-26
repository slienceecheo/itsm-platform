package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import org.apache.fesod.sheet.annotation.ExcelIgnoreUnannotated;
import org.apache.fesod.sheet.annotation.ExcelProperty;

/**
 * 管理后台 - ITSM 工单报表 Excel 导出行 VO
 *
 * 导出口径：把 {@code GET /itsm/ticket/report/summary} 的五个指标拍平成三列（指标 / 分组 / 数值），
 * 由基座 {@code ExcelUtils.write}（Fesod / EasyExcel）写出 Excel。
 */
@Schema(description = "管理后台 - 工单报表 Excel 导出 Response VO")
@Data
@ExcelIgnoreUnannotated
public class TicketReportExcelVO {

    @Schema(description = "指标名称", requiredMode = Schema.RequiredMode.REQUIRED, example = "按状态分布")
    @ExcelProperty("指标")
    private String metric;

    @Schema(description = "分组 / 对象：状态名、分类名、处理人昵称或「全部」", requiredMode = Schema.RequiredMode.REQUIRED, example = "已关闭")
    @ExcelProperty("分组")
    private String group;

    @Schema(description = "数值：计数为整数，平均处理时长为分钟（两位小数），SLA 达成率为百分比（两位小数）",
            requiredMode = Schema.RequiredMode.REQUIRED, example = "12")
    @ExcelProperty("数值")
    private String value;

}
