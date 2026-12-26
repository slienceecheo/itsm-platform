package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.excel.core.util.ExcelUtils;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportExcelVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportSummaryRespVO;
import cn.iocoder.yudao.module.itsm.service.report.TicketReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

import static cn.iocoder.yudao.framework.apilog.core.enums.OperateTypeEnum.EXPORT;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * ITSM 工单报表接口（Task 10，实施文档 §8.1 / §8.3）
 *
 * 权限（Task 12 需要在菜单 SQL 中补齐，否则接口 403）：
 * <ul>
 *     <li>{@code itsm:report:query}：报表查询（summary）</li>
 *     <li>{@code itsm:report:export}：报表 Excel 导出（export）</li>
 * </ul>
 */
@Tag(name = "管理后台 - ITSM 工单报表")
@RestController
@RequestMapping("/itsm/ticket/report")
@Validated
public class TicketReportController {

    @Resource
    private TicketReportService ticketReportService;

    @GetMapping("/summary")
    @Operation(summary = "查询工单报表汇总", description = "一次返回工单总量、按状态分布、按分类分布、平均处理时长、SLA 达成率、按处理人排行")
    @PreAuthorize("@ss.hasPermission('itsm:report:query')")
    public CommonResult<TicketReportSummaryRespVO> getSummary() {
        return success(ticketReportService.getSummary());
    }

    @GetMapping("/export")
    @Operation(summary = "导出工单报表 Excel")
    @PreAuthorize("@ss.hasPermission('itsm:report:export')")
    @ApiAccessLog(operateType = EXPORT)
    public void exportExcel(HttpServletResponse response) throws IOException {
        ExcelUtils.write(response, "工单报表.xls", "数据", TicketReportExcelVO.class,
                ticketReportService.getExcelRows());
    }

}
