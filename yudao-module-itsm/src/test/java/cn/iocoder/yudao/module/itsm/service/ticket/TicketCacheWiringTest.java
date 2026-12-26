package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateService;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketServiceImpl} 的工单详情缓存接线 + 深分页选择的单元测试类（设计文档 §6.8.1 / §6.8.2）
 *
 * 装配：H2 + 真实 Mapper；{@link TicketCacheService} 用 Mock 代替（缓存逻辑自身在 TicketCacheTest 覆盖）。
 */
@Import({TicketServiceImpl.class})
public class TicketCacheWiringTest extends BaseDbUnitTest {

    @Resource
    private TicketServiceImpl ticketService;

    @Resource
    private TicketMapper ticketMapper;

    @MockitoBean
    private TicketCacheService ticketCacheService;

    @MockitoBean
    private TicketFlowService ticketFlowService;

    @MockitoBean
    private BpmTaskQueryService bpmTaskQueryService;

    @MockitoBean
    private BpmTaskUpdateService bpmTaskUpdateService;

    @MockitoBean
    private BpmProcessInstanceUpdateService bpmProcessInstanceUpdateService;

    @MockitoBean
    private AdminUserApi adminUserApi;

    @MockitoBean
    private SlaService slaService;

    @Test
    public void testGetTicket_usesCacheService() {
        TicketDO cached = new TicketDO().setId(10L).setTicketNo("T202612260001").setStatus(0);
        when(ticketCacheService.get(10L)).thenReturn(cached);

        TicketDO result = ticketService.getTicket(10L);

        assertEquals(10L, result.getId());
        verify(ticketCacheService).get(10L);
    }

    @Test
    public void testUpdateTicketStatus_evictsCache() {
        // mock 数据：一张 NEW 状态工单
        TicketDO ticket = new TicketDO().setTicketNo("T202612260001").setTitle("登录失败")
                .setPriority(1).setStatus(TicketStatusEnum.NEW.getStatus()).setReporterId(1L)
                .setReporterDeptId(100L).setSlaStatus(0);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);

        // 调用：NEW → ASSIGNED（CAS 成功）
        ticketService.updateTicketStatus(ticket.getId(), TicketStatusEnum.NEW, TicketStatusEnum.ASSIGNED);

        // 断言：写时失效被调用
        verify(ticketCacheService).evict(ticket.getId());
    }

    @Test
    public void testUpdateTicketStatus_casFailed_noEvict() {
        // mock 数据：一张 ASSIGNED 状态工单
        TicketDO ticket = new TicketDO().setTicketNo("T202612260002").setTitle("登录失败")
                .setPriority(1).setStatus(TicketStatusEnum.ASSIGNED.getStatus()).setReporterId(1L)
                .setReporterDeptId(100L).setSlaStatus(0);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);

        // 调用：CAS 前置状态不对 → 抛 TICKET_STATUS_CHANGED，不 evict
        try {
            ticketService.updateTicketStatus(ticket.getId(), TicketStatusEnum.NEW, TicketStatusEnum.ASSIGNED);
        } catch (Exception ignored) {
            // expected
        }
        verify(ticketCacheService, org.mockito.Mockito.never()).evict(anyLong());
    }

    // ========== 深分页选择（设计文档 §6.8.2） ==========

    @Test
    public void testGetTicketPage_deepPage_usesDeferredJoin() {
        // mock 数据：11 条同状态工单；阈值下调为 5（offset = (pageNo-1)*pageSize > 5 时走延迟关联）
        org.springframework.test.util.ReflectionTestUtils.setField(ticketService, "deepPageOffsetThreshold", 5L);
        for (int i = 1; i <= 11; i++) {
            TicketDO ticket = new TicketDO().setTicketNo(String.format("T20261226%04d", i))
                    .setTitle("标题-" + i).setPriority(TicketPriorityEnum.LOW.getPriority())
                    .setStatus(TicketStatusEnum.NEW.getStatus()).setReporterId(1L).setReporterDeptId(100L)
                    .setSlaStatus(0);
            ticket.setTenantId(1L);
            ticketMapper.insert(ticket);
        }
        cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.setTenantId(1L);
        try {
            // pageNo=3, pageSize=3 → offset=6 > 5 → 延迟关联
            TicketPageReqVO reqVO = new TicketPageReqVO();
            reqVO.setPageNo(3);
            reqVO.setPageSize(3);
            reqVO.setStatus(TicketStatusEnum.NEW.getStatus());
            var result = ticketService.getTicketPage(reqVO);
            // 总数 11，第 3 页 3 条，按 id 倒序的切片
            assertEquals(11L, result.getTotal());
            assertEquals(3, result.getList().size());
            assertTrue(result.getList().get(0).getId() > result.getList().get(1).getId());

            // 浅分页（pageNo=1 → offset=0 ≤ 5）仍走普通分页，结果与延迟关联一致
            reqVO.setPageNo(1);
            var page1 = ticketService.getTicketPage(reqVO);
            assertEquals(11L, page1.getTotal());
            assertEquals(3, page1.getList().size());
            assertTrue(page1.getList().get(0).getId() > result.getList().get(0).getId());
        } finally {
            cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.clear();
        }
    }

    @Test
    public void testGetTicketPage_deepPageWithKeyword_fallsBackToNormalPage() {
        // 场景：深分页但带关键词（延迟关联不支持模糊匹配）→ 走普通分页，结果正确
        org.springframework.test.util.ReflectionTestUtils.setField(ticketService, "deepPageOffsetThreshold", 0L);
        for (int i = 1; i <= 3; i++) {
            TicketDO ticket = new TicketDO().setTicketNo(String.format("T20261226%04d", i))
                    .setTitle("登录失败-" + i).setPriority(TicketPriorityEnum.LOW.getPriority())
                    .setStatus(TicketStatusEnum.NEW.getStatus()).setReporterId(1L).setReporterDeptId(100L)
                    .setSlaStatus(0);
            ticket.setTenantId(1L);
            ticketMapper.insert(ticket);
        }
        TicketPageReqVO reqVO = new TicketPageReqVO();
        reqVO.setPageNo(2);
        reqVO.setPageSize(2);
        reqVO.setKeyword("登录");
        var result = ticketService.getTicketPage(reqVO);
        assertEquals(3L, result.getTotal());
        assertEquals(1, result.getList().size());
    }

}
