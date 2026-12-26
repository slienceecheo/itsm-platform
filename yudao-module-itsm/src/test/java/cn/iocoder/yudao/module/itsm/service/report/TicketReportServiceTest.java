package cn.iocoder.yudao.module.itsm.service.report;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketAssigneeRankRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCountRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportExcelVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportSummaryRespVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketReportServiceImpl} 的单元测试类（Task 10，实施文档 §8.1 五个指标）
 *
 * 装配：H2 + 真实 TicketMapper + 真实 TicketReportServiceImpl；AdminUserApi 用 Mock 代替
 * （BaseDbUnitTest 切片里没有 system 模块的 Bean，处理人昵称由 AdminUserApi 拼接）。
 *
 * 所有统计 SQL 都显式带 tenant_id + deleted = 0（与 TicketMapper#selectPageByDeferredJoin 一致），
 * 因此这里可以在切片里用 TenantContextHolder 切换租户验证隔离。
 */
@Import(TicketReportServiceImpl.class)
public class TicketReportServiceTest extends BaseDbUnitTest {

    private static final Long TENANT_1 = 1L;
    private static final Long TENANT_2 = 2L;

    @Resource
    private TicketReportServiceImpl ticketReportService;

    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private DataSource dataSource;

    @MockitoBean
    private AdminUserApi adminUserApi;

    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    public void setUp() {
        jdbcTemplate = new JdbcTemplate(dataSource);
        TenantContextHolder.setTenantId(TENANT_1);
    }

    @AfterEach
    public void tearDown() {
        TenantContextHolder.clear();
    }

    // ========== countByStatus ==========

    @Test
    public void testCountByStatus() {
        // mock 数据：租户 1 各种状态（含 0 条的状态），另有一条租户 2、一条逻辑删除
        insertTicket("T202612260001", TicketStatusEnum.NEW, TENANT_1);
        insertTicket("T202612260002", TicketStatusEnum.NEW, TENANT_1);
        insertTicket("T202612260003", TicketStatusEnum.ASSIGNED, TENANT_1);
        insertTicket("T202612260004", TicketStatusEnum.CLOSED, TENANT_1);
        insertTicket("T202612260005", TicketStatusEnum.CLOSED, TENANT_2);
        TicketDO deleted = insertTicket("T202612260006", TicketStatusEnum.NEW, TENANT_1);
        ticketMapper.deleteById(deleted.getId());

        // 调用
        List<TicketCountRespVO> list = ticketReportService.countByStatus();

        // 断言：枚举顺序 0..4 固定 5 行，0 条的状态也返回（便于前端图表直接渲染）
        assertEquals(5, list.size());
        assertStatusCount(list.get(0), TicketStatusEnum.NEW, 2L);
        assertStatusCount(list.get(1), TicketStatusEnum.ASSIGNED, 1L);
        assertStatusCount(list.get(2), TicketStatusEnum.PROCESSING, 0L);
        assertStatusCount(list.get(3), TicketStatusEnum.PENDING_ACCEPT, 0L);
        assertStatusCount(list.get(4), TicketStatusEnum.CLOSED, 1L);
    }

    @Test
    public void testCountByStatus_empty() {
        List<TicketCountRespVO> list = ticketReportService.countByStatus();
        assertEquals(5, list.size());
        assertTrue(list.stream().allMatch(vo -> vo.getCount() == 0L));
    }

    // ========== countByCategory ==========

    @Test
    public void testCountByCategory() {
        // mock 数据：分类 10 / 20（租户 1）、分类 30（租户 2）、分类 40（租户 1 但逻辑删除）
        insertCategory(10L, "网络故障", TENANT_1, false);
        insertCategory(20L, "账号问题", TENANT_1, false);
        insertCategory(30L, "其他租户分类", TENANT_2, false);
        insertCategory(40L, "已删除分类", TENANT_1, true);
        // 工单：分类 10 两条；分类 20、跨租户分类 30、已删除分类 40、未分类（null）各一条；租户 2 一条
        insertTicket("T202612260001", TicketStatusEnum.NEW, TENANT_1, 10L, null, null, null, null);
        insertTicket("T202612260002", TicketStatusEnum.CLOSED, TENANT_1, 10L, null, null, null, null);
        insertTicket("T202612260003", TicketStatusEnum.NEW, TENANT_1, 20L, null, null, null, null);
        insertTicket("T202612260004", TicketStatusEnum.NEW, TENANT_1, 30L, null, null, null, null);
        insertTicket("T202612260005", TicketStatusEnum.NEW, TENANT_1, 40L, null, null, null, null);
        insertTicket("T202612260006", TicketStatusEnum.NEW, TENANT_1, null, null, null, null, null);
        insertTicket("T202612260007", TicketStatusEnum.NEW, TENANT_2, 10L, null, null, null, null);

        // 调用
        List<TicketCountRespVO> list = ticketReportService.countByCategory();

        // 断言：当前租户（租户 1）实际有 5 个分组：10（2 条）、20（1）、30（1）、40（1）、未分类 null（1）；
        // 租户 2 的工单不参与统计（分类 10 在租户 2 的工单不额外增加 10 的数量）
        assertEquals(5, list.size());
        Map<Long, TicketCountRespVO> byId = new HashMap<>();
        for (TicketCountRespVO vo : list) {
            byId.put(vo.getGroupId(), vo);
        }
        // 数量最多的排最前
        assertEquals(10L, list.get(0).getGroupId());
        assertEquals(2L, list.get(0).getCount());
        assertEquals("网络故障", list.get(0).getGroupName());
        // 分类 20
        assertEquals(1L, byId.get(20L).getCount());
        assertEquals("账号问题", byId.get(20L).getGroupName());
        // 分类 30 属于租户 2：票在当前租户，但分类名不能跨租户拼出来
        assertEquals(1L, byId.get(30L).getCount());
        assertNull(byId.get(30L).getGroupName());
        // 分类 40 已逻辑删除：不返回名字
        assertEquals(1L, byId.get(40L).getCount());
        assertNull(byId.get(40L).getGroupName());
        // 未分类（category_id 为空）
        assertTrue(byId.containsKey(null));
        assertEquals(1L, byId.get(null).getCount());
        assertNull(byId.get(null).getGroupName());
    }

    @Test
    public void testCountByCategory_empty() {
        assertTrue(ticketReportService.countByCategory().isEmpty());
    }

    // ========== slaAchieveRate ==========

    @Test
    public void testSlaAchieveRate() {
        LocalDateTime createTime = LocalDateTime.of(2026, 1, 1, 10, 0);
        LocalDateTime dueTime = LocalDateTime.of(2026, 1, 1, 12, 0);
        // 1. 达成：解决时间早于 SLA 截止
        insertTicket("T202612260001", TicketStatusEnum.CLOSED, TENANT_1, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);
        // 2. 达成（边界）：解决时间恰好等于 SLA 截止
        insertTicket("T202612260002", TicketStatusEnum.CLOSED, TENANT_1, createTime, dueTime, dueTime);
        // 3. 未达成：解决时间晚于 SLA 截止
        insertTicket("T202612260003", TicketStatusEnum.CLOSED, TENANT_1, createTime,
                LocalDateTime.of(2026, 1, 1, 12, 30), dueTime);
        // 4. 未达成（无解决时间）：已关闭且有 SLA，但 resolved_time 为空 → 进分母、不进分子
        insertTicket("T202612260004", TicketStatusEnum.CLOSED, TENANT_1, createTime, null, dueTime);
        // 5. 已关闭但没有 SLA（sla_due_time 为空）→ 不进分母
        insertTicket("T202612260005", TicketStatusEnum.CLOSED, TENANT_1, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), null);
        // 6. 未关闭（待验收）且有 SLA → 不进分母
        insertTicket("T202612260006", TicketStatusEnum.PENDING_ACCEPT, TENANT_1, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);
        // 7. 租户 2 的已关闭达成工单 → 不参与统计
        insertTicket("T202612260007", TicketStatusEnum.CLOSED, TENANT_2, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);

        // 调用：分母 4（1/2/3/4），分子 2（1/2）→ 0.5
        assertEquals(2.0 / 4, ticketReportService.slaAchieveRate(), 1e-9);
    }

    @Test
    public void testSlaAchieveRate_zeroDenominator() {
        // 空库：分母为 0 → 0.0
        assertEquals(0.0, ticketReportService.slaAchieveRate(), 1e-9);

        // 有已关闭工单但没有 SLA、有带 SLA 但未关闭的工单 → 分母仍为 0 → 0.0
        LocalDateTime createTime = LocalDateTime.of(2026, 1, 1, 10, 0);
        insertTicket("T202612260001", TicketStatusEnum.CLOSED, TENANT_1, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), null);
        insertTicket("T202612260002", TicketStatusEnum.PROCESSING, TENANT_1, createTime, null,
                LocalDateTime.of(2026, 1, 1, 12, 0));
        assertEquals(0.0, ticketReportService.slaAchieveRate(), 1e-9);
    }

    // ========== avgResolveMinutes ==========

    @Test
    public void testAvgResolveMinutes() {
        LocalDateTime createTime = LocalDateTime.of(2026, 1, 1, 10, 0);
        // 1. 90 分 45 秒 = 90.75 分钟
        insertTicket("T202612260001", TicketStatusEnum.CLOSED, TENANT_1, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 30, 45), null);
        // 2. 30 分 15 秒 = 30.25 分钟
        insertTicket("T202612260002", TicketStatusEnum.CLOSED, TENANT_1, createTime,
                LocalDateTime.of(2026, 1, 1, 10, 30, 15), null);
        // 3. 未解决（resolved_time 为空）→ 不参与平均
        insertTicket("T202612260003", TicketStatusEnum.PROCESSING, TENANT_1, createTime, null, null);
        // 4. 租户 2 的已解决工单 → 不参与平均
        insertTicket("T202612260004", TicketStatusEnum.CLOSED, TENANT_2, createTime,
                LocalDateTime.of(2026, 1, 1, 12, 0), null);

        // 调用：(90.75 + 30.25) / 2 = 60.5 分钟
        assertEquals(60.5, ticketReportService.avgResolveMinutes(), 1e-9);
    }

    @Test
    public void testAvgResolveMinutes_empty() {
        // 空库 → 0.0（不返回 null）
        assertEquals(0.0, ticketReportService.avgResolveMinutes(), 1e-9);

        // 只有未解决工单 → 0.0
        insertTicket("T202612260001", TicketStatusEnum.NEW, TENANT_1, LocalDateTime.of(2026, 1, 1, 10, 0),
                null, null);
        assertEquals(0.0, ticketReportService.avgResolveMinutes(), 1e-9);
    }

    // ========== countByAssigneeTop ==========

    @Test
    public void testCountByAssigneeTop() {
        // mock 数据：处理人 100 三单、200 两单、300 一单，未分配（null）两单，租户 2 的处理人 100 四单
        LocalDateTime createTime = LocalDateTime.of(2026, 1, 1, 10, 0);
        for (int i = 1; i <= 3; i++) {
            insertTicket("T20261226010" + i, TicketStatusEnum.CLOSED, TENANT_1, createTime, null, null, 100L);
        }
        for (int i = 1; i <= 2; i++) {
            insertTicket("T20261226020" + i, TicketStatusEnum.PROCESSING, TENANT_1, createTime, null, null, 200L);
        }
        insertTicket("T202612260301", TicketStatusEnum.ASSIGNED, TENANT_1, createTime, null, null, 300L);
        insertTicket("T202612260401", TicketStatusEnum.NEW, TENANT_1, createTime, null, null, null);
        insertTicket("T202612260402", TicketStatusEnum.NEW, TENANT_1, createTime, null, null, null);
        for (int i = 1; i <= 4; i++) {
            insertTicket("T20261226050" + i, TicketStatusEnum.CLOSED, TENANT_2, createTime, null, null, 100L);
        }
        when(adminUserApi.getUserList(anyCollection())).thenReturn(List.of(
                buildUser(100L, "张三"), buildUser(200L, "李四")));

        // 调用
        List<TicketAssigneeRankRespVO> list = ticketReportService.countByAssigneeTop(10);

        // 断言：按数量倒序；未分配的工单不计入排行；租户 2 不计入
        assertEquals(3, list.size());
        assertRank(list.get(0), 100L, "张三", 3L);
        assertRank(list.get(1), 200L, "李四", 2L);
        // 用户 300 不存在（AdminUserApi 没返回）→ 昵称为空
        assertRank(list.get(2), 300L, null, 1L);

        // limit：只取前 2
        List<TicketAssigneeRankRespVO> top2 = ticketReportService.countByAssigneeTop(2);
        assertEquals(2, top2.size());
        assertEquals(100L, top2.get(0).getAssigneeId());
        assertEquals(200L, top2.get(1).getAssigneeId());
    }

    @Test
    public void testCountByAssigneeTop_emptyAndLimit() {
        // 空库 → 空列表，且不调用 AdminUserApi
        assertTrue(ticketReportService.countByAssigneeTop(10).isEmpty());

        insertTicket("T202612260001", TicketStatusEnum.CLOSED, TENANT_1, LocalDateTime.of(2026, 1, 1, 10, 0),
                null, null, 100L);
        // limit <= 0 → 空列表
        assertTrue(ticketReportService.countByAssigneeTop(0).isEmpty());
        assertTrue(ticketReportService.countByAssigneeTop(-1).isEmpty());
    }

    // ========== getSummary + 租户隔离 ==========

    @Test
    public void testGetSummary() {
        LocalDateTime createTime = LocalDateTime.of(2026, 1, 1, 10, 0);
        LocalDateTime dueTime = LocalDateTime.of(2026, 1, 1, 11, 0);
        insertCategory(10L, "网络故障", TENANT_1, false);
        // 两张已关闭且 SLA 达成（每张 60 分钟），处理人 100
        insertTicket("T202612260001", TicketStatusEnum.CLOSED, TENANT_1, 10L, 100L, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);
        insertTicket("T202612260002", TicketStatusEnum.CLOSED, TENANT_1, 10L, 100L, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);
        // 一张处理中（无 SLA、未解决），处理人 200
        insertTicket("T202612260003", TicketStatusEnum.PROCESSING, TENANT_1, null, 200L, createTime, null, null);
        when(adminUserApi.getUserList(anyCollection())).thenReturn(List.of(
                buildUser(100L, "张三"), buildUser(200L, "李四")));

        TicketReportSummaryRespVO summary = ticketReportService.getSummary();

        assertEquals(3L, summary.getTotalCount());
        assertEquals(5, summary.getStatusCounts().size());
        assertStatusCount(summary.getStatusCounts().get(2), TicketStatusEnum.PROCESSING, 1L);
        assertStatusCount(summary.getStatusCounts().get(4), TicketStatusEnum.CLOSED, 2L);
        assertEquals(2, summary.getCategoryCounts().size());
        assertEquals(10L, summary.getCategoryCounts().get(0).getGroupId());
        assertEquals(2L, summary.getCategoryCounts().get(0).getCount());
        assertEquals("网络故障", summary.getCategoryCounts().get(0).getGroupName());
        assertEquals(60.0, summary.getAvgResolveMinutes(), 1e-9);
        assertEquals(1.0, summary.getSlaAchieveRate(), 1e-9);
        assertEquals(2, summary.getAssigneeRanks().size());
        assertEquals(100L, summary.getAssigneeRanks().get(0).getAssigneeId());
        assertEquals(2L, summary.getAssigneeRanks().get(0).getCount());
        assertEquals("张三", summary.getAssigneeRanks().get(0).getAssigneeNickname());
    }

    @Test
    public void testTenantIsolation_switchTenant() {
        LocalDateTime createTime = LocalDateTime.of(2026, 1, 1, 10, 0);
        LocalDateTime dueTime = LocalDateTime.of(2026, 1, 1, 11, 0);
        // 租户 1：一张已关闭、SLA 达成、处理人 100、分类 10
        insertCategory(10L, "网络故障", TENANT_1, false);
        insertTicket("T202612260001", TicketStatusEnum.CLOSED, TENANT_1, 10L, 100L, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);
        // 租户 2：两张已关闭、SLA 未达成（120 分钟）、处理人 100、未分类
        insertTicket("T202612260002", TicketStatusEnum.CLOSED, TENANT_2, null, 100L, createTime,
                LocalDateTime.of(2026, 1, 1, 12, 0), dueTime);
        insertTicket("T202612260003", TicketStatusEnum.CLOSED, TENANT_2, null, 100L, createTime,
                LocalDateTime.of(2026, 1, 1, 12, 0), dueTime);
        when(adminUserApi.getUserList(anyCollection())).thenReturn(List.of(buildUser(100L, "张三")));

        // 切到租户 2：所有指标只看到租户 2 的两张工单
        TenantContextHolder.setTenantId(TENANT_2);
        TicketReportSummaryRespVO summary = ticketReportService.getSummary();
        assertEquals(2L, summary.getTotalCount());
        assertStatusCount(summary.getStatusCounts().get(4), TicketStatusEnum.CLOSED, 2L);
        assertStatusCount(summary.getStatusCounts().get(0), TicketStatusEnum.NEW, 0L);
        assertEquals(1, summary.getCategoryCounts().size());
        assertNull(summary.getCategoryCounts().get(0).getGroupId());
        assertNull(summary.getCategoryCounts().get(0).getGroupName());
        assertEquals(120.0, summary.getAvgResolveMinutes(), 1e-9);
        assertEquals(0.0, summary.getSlaAchieveRate(), 1e-9);
        assertEquals(1, summary.getAssigneeRanks().size());
        assertEquals(2L, summary.getAssigneeRanks().get(0).getCount());

        // 切回租户 1：只看到租户 1 的一张工单
        TenantContextHolder.setTenantId(TENANT_1);
        TicketReportSummaryRespVO summary1 = ticketReportService.getSummary();
        assertEquals(1L, summary1.getTotalCount());
        assertEquals(60.0, summary1.getAvgResolveMinutes(), 1e-9);
        assertEquals(1.0, summary1.getSlaAchieveRate(), 1e-9);
    }

    @Test
    public void testGetExcelRows() {
        LocalDateTime createTime = LocalDateTime.of(2026, 1, 1, 10, 0);
        LocalDateTime dueTime = LocalDateTime.of(2026, 1, 1, 11, 0);
        insertCategory(10L, "网络故障", TENANT_1, false);
        // 两张已关闭、SLA 达成（60 分钟）、处理人 100、分类 10
        insertTicket("T202612260001", TicketStatusEnum.CLOSED, TENANT_1, 10L, 100L, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);
        insertTicket("T202612260003", TicketStatusEnum.CLOSED, TENANT_1, 10L, 100L, createTime,
                LocalDateTime.of(2026, 1, 1, 11, 0), dueTime);
        // 一张处理中、未分类、处理人 200
        insertTicket("T202612260002", TicketStatusEnum.PROCESSING, TENANT_1, null, 200L, createTime, null, null);
        when(adminUserApi.getUserList(anyCollection())).thenReturn(List.of(
                buildUser(100L, "张三"), buildUser(200L, "李四")));

        List<TicketReportExcelVO> rows = ticketReportService.getExcelRows();

        // 断言：总量(1) + 状态(5) + 分类(2) + 平均处理时长(1) + SLA 达成率(1) + 处理人排行(2) = 12 行
        assertEquals(12, rows.size());
        // 1. 工单总量
        assertExcelRow(rows.get(0), "工单总量", "全部", "3");
        // 2. 按状态分布：0 新建（0）.. 4 已关闭（2）
        assertExcelRow(rows.get(1), "按状态分布", "新建", "0");
        assertExcelRow(rows.get(3), "按状态分布", "处理中", "1");
        assertExcelRow(rows.get(5), "按状态分布", "已关闭", "2");
        // 3. 按分类分布：分类 10（2 条）名字正常；未分类（1 条）显示「未分类」
        assertExcelRow(rows.get(6), "按分类分布", "网络故障", "2");
        assertExcelRow(rows.get(7), "按分类分布", "未分类", "1");
        // 4. 平均处理时长（两张已解决工单都 60 分钟 = 60.00 分钟）
        assertExcelRow(rows.get(8), "平均处理时长（分钟）", "全部", "60.00");
        // 5. SLA 达成率（2/2 = 100.00%）
        assertExcelRow(rows.get(9), "SLA 达成率（%）", "全部", "100.00");
        // 6. 按处理人排行：100（张三）2 张 > 200（李四）1 张
        assertExcelRow(rows.get(10), "按处理人排行", "张三", "2");
        assertExcelRow(rows.get(11), "按处理人排行", "李四", "1");
    }

    @Test
    public void testGetExcelRows_empty() {
        List<TicketReportExcelVO> rows = ticketReportService.getExcelRows();
        // 空库：总量(1) + 状态(5) + 平均处理时长(1) + SLA 达成率(1) = 8 行（分类与处理人排行为空）
        assertEquals(8, rows.size());
        assertExcelRow(rows.get(0), "工单总量", "全部", "0");
        assertExcelRow(rows.get(6), "平均处理时长（分钟）", "全部", "0.00");
        assertExcelRow(rows.get(7), "SLA 达成率（%）", "全部", "0.00");
        verify(adminUserApi, never()).getUserList(anyCollection());
    }

    @Test
    public void testNoTenantContext_failFast() {
        // 没有租户上下文时必须报错（不能静默返回全租户或 0 数据）
        TenantContextHolder.clear();
        assertThrows(NullPointerException.class, () -> ticketReportService.countByStatus());
        assertThrows(NullPointerException.class, () -> ticketReportService.countByCategory());
        assertThrows(NullPointerException.class, () -> ticketReportService.slaAchieveRate());
        assertThrows(NullPointerException.class, () -> ticketReportService.avgResolveMinutes());
        assertThrows(NullPointerException.class, () -> ticketReportService.countByAssigneeTop(10));
        assertThrows(NullPointerException.class, () -> ticketReportService.getSummary());
    }

    // ========== 辅助方法 ==========

    private void assertStatusCount(TicketCountRespVO vo, TicketStatusEnum expected, long expectedCount) {
        assertNotNull(vo);
        assertEquals(expected.getStatus().longValue(), vo.getGroupId());
        assertEquals(expected.getName(), vo.getGroupName());
        assertEquals(expectedCount, vo.getCount());
    }

    private void assertRank(TicketAssigneeRankRespVO vo, Long assigneeId, String nickname, long count) {
        assertNotNull(vo);
        assertEquals(assigneeId, vo.getAssigneeId());
        assertEquals(nickname, vo.getAssigneeNickname());
        assertEquals(count, vo.getCount());
    }

    private void assertExcelRow(TicketReportExcelVO vo, String metric, String group, String value) {
        assertNotNull(vo);
        assertEquals(metric, vo.getMetric());
        assertEquals(group, vo.getGroup());
        assertEquals(value, vo.getValue());
    }

    private void insertCategory(Long id, String name, Long tenantId, boolean deleted) {
        jdbcTemplate.update("INSERT INTO itsm_ticket_category (id, name, tenant_id, deleted) VALUES (?, ?, ?, ?)",
                id, name, tenantId, deleted);
    }

    private TicketDO insertTicket(String ticketNo, TicketStatusEnum status, Long tenantId) {
        return insertTicket(ticketNo, status, tenantId, null, null, LocalDateTime.of(2026, 1, 1, 10, 0), null, null);
    }

    private TicketDO insertTicket(String ticketNo, TicketStatusEnum status, Long tenantId,
                                  LocalDateTime createTime, LocalDateTime resolvedTime, LocalDateTime slaDueTime) {
        return insertTicket(ticketNo, status, tenantId, null, null, createTime, resolvedTime, slaDueTime);
    }

    private TicketDO insertTicket(String ticketNo, TicketStatusEnum status, Long tenantId, LocalDateTime createTime,
                                  LocalDateTime resolvedTime, LocalDateTime slaDueTime, Long assigneeId) {
        return insertTicket(ticketNo, status, tenantId, null, assigneeId, createTime, resolvedTime, slaDueTime);
    }

    private TicketDO insertTicket(String ticketNo, TicketStatusEnum status, Long tenantId, Long categoryId,
                                  Long assigneeId, LocalDateTime createTime, LocalDateTime resolvedTime,
                                  LocalDateTime slaDueTime) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle("标题-" + ticketNo)
                .setContent("内容").setCategoryId(categoryId)
                .setPriority(TicketPriorityEnum.MEDIUM.getPriority()).setStatus(status.getStatus())
                .setReporterId(1L).setReporterDeptId(100L).setAssigneeId(assigneeId)
                .setSlaDueTime(slaDueTime).setSlaStatus(0).setResolvedTime(resolvedTime);
        if (createTime != null) {
            ticket.setCreateTime(createTime);
        }
        ticket.setTenantId(tenantId);
        ticketMapper.insert(ticket);
        return ticket;
    }

    private static AdminUserRespDTO buildUser(Long id, String nickname) {
        AdminUserRespDTO user = new AdminUserRespDTO();
        user.setId(id);
        user.setNickname(nickname);
        return user;
    }

}
