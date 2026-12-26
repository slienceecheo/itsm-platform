package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.apilog.core.enums.OperateTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketAssigneeRankRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCountRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportExcelVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportSummaryRespVO;
import cn.iocoder.yudao.module.itsm.service.report.TicketReportService;
import org.apache.fesod.sheet.FesodSheet;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketReportController} 的单元测试类（Task 10）
 *
 * 覆盖：接口约定（URL / 权限 / @ApiAccessLog(EXPORT)）、summary 委托、export 真实调用基座
 * {@code ExcelUtils.write} 把 xlsx 写入 {@link MockHttpServletResponse}（断言响应头 + 用 Fesod 读回内容）。
 * 指标口径在 {@link cn.iocoder.yudao.module.itsm.service.report.TicketReportServiceTest} 覆盖。
 */
public class TicketReportControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketReportController ticketReportController;

    @Mock
    private TicketReportService ticketReportService;

    // ========== 接口约定 ==========

    @Test
    public void testRequestMapping() {
        assertEquals("/itsm/ticket/report", TicketReportController.class.getAnnotation(RequestMapping.class).value()[0]);
    }

    @Test
    public void testGetSummary_contract() throws NoSuchMethodException {
        Method method = TicketReportController.class.getMethod("getSummary");
        // 断言 URL
        assertEquals("/summary", method.getAnnotation(GetMapping.class).value()[0]);
        // 断言权限（Task 12 菜单 SQL 需补齐 itsm:report:query）
        assertEquals("@ss.hasPermission('itsm:report:query')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testExportExcel_contract() throws NoSuchMethodException {
        Method method = TicketReportController.class.getMethod("exportExcel",
                jakarta.servlet.http.HttpServletResponse.class);
        // 断言 URL
        assertEquals("/export", method.getAnnotation(GetMapping.class).value()[0]);
        // 断言权限（Task 12 菜单 SQL 需补齐 itsm:report:export）
        assertEquals("@ss.hasPermission('itsm:report:export')",
                method.getAnnotation(PreAuthorize.class).value());
        // 断言操作日志：导出类型（与基座 UserController.exportUserExcel 一致）
        ApiAccessLog accessLog = method.getAnnotation(ApiAccessLog.class);
        assertNotNull(accessLog);
        assertEquals(1, accessLog.operateType().length);
        assertEquals(OperateTypeEnum.EXPORT, accessLog.operateType()[0]);
    }

    // ========== 行为 ==========

    @Test
    public void testGetSummary_success() {
        TicketReportSummaryRespVO summary = new TicketReportSummaryRespVO()
                .setTotalCount(3L)
                .setStatusCounts(List.of(new TicketCountRespVO()
                        .setGroupId(4L).setGroupName("已关闭").setCount(2L)))
                .setCategoryCounts(List.of())
                .setAvgResolveMinutes(45.5)
                .setSlaAchieveRate(0.5)
                .setAssigneeRanks(List.of(new TicketAssigneeRankRespVO()
                        .setAssigneeId(100L).setAssigneeNickname("张三").setCount(2L)));
        when(ticketReportService.getSummary()).thenReturn(summary);

        CommonResult<TicketReportSummaryRespVO> result = ticketReportController.getSummary();

        assertEquals(0, result.getCode());
        assertEquals(3L, result.getData().getTotalCount());
        assertEquals(45.5, result.getData().getAvgResolveMinutes(), 1e-9);
        assertEquals(0.5, result.getData().getSlaAchieveRate(), 1e-9);
        verify(ticketReportService).getSummary();
    }

    @Test
    public void testExportExcel_writesXlsx() throws Exception {
        List<TicketReportExcelVO> rows = List.of(
                new TicketReportExcelVO().setMetric("工单总量").setGroup("全部").setValue("3"),
                new TicketReportExcelVO().setMetric("按状态分布").setGroup("已关闭").setValue("2"),
                new TicketReportExcelVO().setMetric("SLA 达成率（%）").setGroup("全部").setValue("50.00"));
        when(ticketReportService.getExcelRows()).thenReturn(rows);
        MockHttpServletResponse response = new MockHttpServletResponse();

        // 调用：Controller 直接调基座 ExcelUtils.write（Fesod）把工作簿写进 response
        ticketReportController.exportExcel(response);

        // 断言 1：响应头 / contentType
        byte[] body = response.getContentAsByteArray();
        assertTrue(body.length > 0, "export body should not be empty");
        String contentDisposition = response.getHeader("Content-Disposition");
        assertNotNull(contentDisposition);
        assertTrue(contentDisposition.startsWith("attachment;filename="), contentDisposition);
        assertEquals("application/vnd.ms-excel;charset=UTF-8", response.getContentType());
        // 断言 2：xlsx 魔数（PK zip 头）
        assertEquals('P', body[0]);
        assertEquals('K', body[1]);
        // 断言 3：用 Fesod 读回，表头 3 列 + 3 行数据，内容与 VO 一致
        List<TicketReportExcelVO> readBack = FesodSheet.read(new java.io.ByteArrayInputStream(body),
                        TicketReportExcelVO.class, new org.apache.fesod.sheet.event.SyncReadListener())
                .autoCloseStream(false).sheet().doReadSync();
        assertEquals(3, readBack.size());
        assertEquals("工单总量", readBack.get(0).getMetric());
        assertEquals("全部", readBack.get(0).getGroup());
        assertEquals("3", readBack.get(0).getValue());
        assertEquals("SLA 达成率（%）", readBack.get(2).getMetric());
        assertEquals("50.00", readBack.get(2).getValue());
        verify(ticketReportService).getExcelRows();
    }

    @Test
    public void testExportExcel_emptyRows_stillWritesHeader() throws Exception {
        when(ticketReportService.getExcelRows()).thenReturn(List.of());
        MockHttpServletResponse response = new MockHttpServletResponse();

        ticketReportController.exportExcel(response);

        byte[] body = response.getContentAsByteArray();
        assertTrue(body.length > 0);
        // 读回为空列表，但文件本身可解析（有表头）
        List<TicketReportExcelVO> readBack = FesodSheet.read(new java.io.ByteArrayInputStream(body),
                        TicketReportExcelVO.class, new org.apache.fesod.sheet.event.SyncReadListener())
                .autoCloseStream(false).sheet().doReadSync();
        assertTrue(readBack.isEmpty());
        // 文件名用 UTF-8 编码（工单报表.xls）
        String contentDisposition = response.getHeader("Content-Disposition");
        assertTrue(contentDisposition.contains(java.net.URLEncoder.encode("工单报表.xls", StandardCharsets.UTF_8)),
                contentDisposition);
    }

}
