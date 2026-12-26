package cn.iocoder.yudao.module.itsm.framework.datapermission;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.datapermission.config.YudaoDataPermissionAutoConfiguration;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateService;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.report.TicketReportServiceImpl;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchServiceDbImpl;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketFlowService;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketServiceImpl;
import cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.when;

/**
 * {@link ItsmTicketDataPermissionRule} 的端到端（H2 + 真实 MyBatis 拦截器）集成测试
 *
 * 目的：证明规则不是「只生成好看的表达式」，而是真的被基座
 * {@code DataPermissionInterceptor} 拼进 SQL 的 WHERE，并且：
 * <ul>
 *     <li>普通分页 {@code selectPage} 与深分页（延迟关联 {@code @Select}）都被过滤；</li>
 *     <li>总数也是过滤后的数量（延迟关联的 count SQL 同样被改写）；</li>
 *     <li>无登录用户（定时任务 / 事件 / MQ 消费者）不过滤；</li>
 *     <li>详情缓存命中（绕过 SQL）时由 {@link TicketServiceImpl#getTicket} 的 Java 侧校验兜底。</li>
 * </ul>
 *
 * 装配：在标准 {@code BaseDbUnitTest} 切片上额外导入基座数据权限自动配置（它会把自己挂到
 * {@code MybatisPlusInterceptor} 上）与 ITSM 规则；{@code PermissionCommonApi} 用 Mock 代替
 * （itsm 切片没有 system 模块的 Bean）。
 */
@Import({YudaoDataPermissionAutoConfiguration.class, ItsmTicketDataPermissionRule.class,
        TicketServiceImpl.class, TicketSearchServiceDbImpl.class, TicketReportServiceImpl.class,
        org.springframework.boot.autoconfigure.aop.AopAutoConfiguration.class})
public class TicketDataPermissionIntegrationTest extends BaseDbUnitTest {

    private static final Long MY_USER_ID = 1L;
    private static final Long MY_DEPT_ID = 100L;
    private static final Long OTHER_DEPT_ID = 200L;

    @Resource
    private TicketServiceImpl ticketService;

    @Resource
    private TicketSearchServiceDbImpl ticketSearchService;

    @Resource
    private TicketReportServiceImpl ticketReportService;

    @Resource
    private TicketMapper ticketMapper;

    /**
     * 强制实例化（单测切片开启了 spring.main.lazy-initialization，不注入的话
     * {@code dataPermissionRuleHandler} 不会创建，也就不会把拦截器挂到 MybatisPlusInterceptor 上）
     */
    @Resource
    private cn.iocoder.yudao.framework.datapermission.core.db.DataPermissionRuleHandler dataPermissionRuleHandler;

    @Resource
    private cn.iocoder.yudao.framework.datapermission.core.aop.DataPermissionAnnotationAdvisor dataPermissionAnnotationAdvisor;

    @MockitoBean
    private PermissionCommonApi permissionCommonApi;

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

    /**
     * 详情缓存：只有「缓存命中」的用例会用到；其余用例让它返回 null（走 DB）
     */
    @MockitoBean
    private TicketCacheService ticketCacheService;

    @BeforeEach
    public void setUp() {
        TenantContextHolder.setTenantId(1L);
    }

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
    }

    // ========== 分页：三级可见范围 ==========

    @Test
    public void testGetTicketPage_selfScope() {
        TicketDO mine = insertTicket("T202612260001", 1L, MY_DEPT_ID, null);
        TicketDO assignedToMe = insertTicket("T202612260002", 2L, OTHER_DEPT_ID, 1L);
        insertTicket("T202612260003", 3L, OTHER_DEPT_ID, 4L);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用
        PageResult<TicketDO> page = ticketService.getTicketPage(new TicketPageReqVO());

        // 断言：我提交的 + 我处理的
        assertEquals(2L, page.getTotal());
        assertEquals(Set.of(mine.getId(), assignedToMe.getId()),
                page.getList().stream().map(TicketDO::getId).collect(Collectors.toSet()));
    }

    @Test
    public void testGetTicketPage_deptScope() {
        TicketDO sameDept = insertTicket("T202612260001", 3L, MY_DEPT_ID, null);
        insertTicket("T202612260002", 4L, OTHER_DEPT_ID, null);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setDeptIds(Set.of(MY_DEPT_ID)));

        // 调用
        PageResult<TicketDO> page = ticketService.getTicketPage(new TicketPageReqVO());

        // 断言：只按「建单时快照的 reporter_dept_id」过滤
        assertEquals(1L, page.getTotal());
        assertEquals(sameDept.getId(), page.getList().get(0).getId());
    }

    @Test
    public void testGetTicketPage_deptAndSelfScope_union() {
        TicketDO sameDept = insertTicket("T202612260001", 3L, MY_DEPT_ID, null);
        TicketDO assignedToMeOtherDept = insertTicket("T202612260002", 4L, OTHER_DEPT_ID, 1L);
        insertTicket("T202612260003", 5L, OTHER_DEPT_ID, 6L);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID))).thenReturn(
                new DeptDataPermissionRespDTO().setDeptIds(Set.of(MY_DEPT_ID)).setSelf(true));

        // 调用
        PageResult<TicketDO> page = ticketService.getTicketPage(new TicketPageReqVO());

        // 断言：部门可见 OR 我处理（跨部门）
        assertEquals(2L, page.getTotal());
        assertEquals(Set.of(sameDept.getId(), assignedToMeOtherDept.getId()),
                page.getList().stream().map(TicketDO::getId).collect(Collectors.toSet()));
    }

    @Test
    public void testGetTicketPage_allScope() {
        insertTicket("T202612260001", 1L, MY_DEPT_ID, null);
        insertTicket("T202612260002", 3L, OTHER_DEPT_ID, null);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setAll(true));

        // 调用 + 断言：全部
        assertEquals(2L, ticketService.getTicketPage(new TicketPageReqVO()).getTotal());
    }

    @Test
    public void testGetTicketPage_noPermission_returnsEmpty() {
        insertTicket("T202612260001", 1L, MY_DEPT_ID, 1L);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO());

        // 调用 + 断言：null = null，查不到任何数据
        PageResult<TicketDO> page = ticketService.getTicketPage(new TicketPageReqVO());
        assertEquals(0L, page.getTotal());
        assertTrue(page.getList().isEmpty());
    }

    @Test
    public void testGetTicketPage_noLoginUser_notFiltered() {
        insertTicket("T202612260001", 1L, MY_DEPT_ID, null);
        insertTicket("T202612260002", 3L, OTHER_DEPT_ID, null);
        // 不设置登录用户：模拟定时任务 / MQ 消费者

        // 调用 + 断言：系统上下文看全部
        assertEquals(2L, ticketService.getTicketPage(new TicketPageReqVO()).getTotal());
    }

    // ========== 深分页（延迟关联 @Select SQL）同样被过滤 ==========

    @Test
    public void testGetTicketPage_deepPage_deferredJoinFiltered() {
        // 深分页阈值下调为 0：pageNo=2 即走延迟关联
        ReflectionTestUtils.setField(ticketService, "deepPageOffsetThreshold", 0L);
        TicketDO mine = insertTicket("T202612260001", 1L, MY_DEPT_ID, null);
        insertTicket("T202612260002", 3L, OTHER_DEPT_ID, null);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用：pageNo=2, pageSize=10 → offset=10 > 0 → 延迟关联；总数也应只统计可见数据
        TicketPageReqVO reqVO = new TicketPageReqVO();
        reqVO.setPageNo(2);
        reqVO.setPageSize(10);
        PageResult<TicketDO> page = ticketService.getTicketPage(reqVO);

        // 断言：总数是过滤后的 1（若延迟关联的 count SQL 没被改写，这里会是 2）
        assertEquals(1L, page.getTotal());
        assertTrue(page.getList().isEmpty());

        // 第 1 页（offset=0，仍走延迟关联）返回我提交的工单
        reqVO.setPageNo(1);
        PageResult<TicketDO> firstPage = ticketService.getTicketPage(reqVO);
        assertEquals(1L, firstPage.getTotal());
        assertEquals(1, firstPage.getList().size());
        assertEquals(mine.getId(), firstPage.getList().get(0).getId());
    }

    // ========== 搜索（db 实现）同样被过滤 ==========

    @Test
    public void testSearch_dbImpl_filtered() {
        TicketDO mine = insertTicket("T202612260001", 1L, MY_DEPT_ID, null);
        insertTicket("T202612260002", 3L, OTHER_DEPT_ID, null);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用
        PageResult<TicketDO> page = ticketSearchService.search(new TicketSearchReqVO());

        // 断言
        assertEquals(1L, page.getTotal());
        assertEquals(mine.getId(), page.getList().get(0).getId());
    }

    // ========== 详情：缓存命中绕过 SQL 时的 Java 侧校验（关键设计陷阱） ==========

    @Test
    public void testGetTicket_cacheHit_outOfScope_returnsNull() {
        // mock 缓存直接返回一张别人部门的工单（缓存 key 不含数据范围，命中时不会经过 SQL）
        TicketDO cached = new TicketDO().setId(10L).setTicketNo("T202612260010")
                .setReporterId(3L).setReporterDeptId(OTHER_DEPT_ID);
        when(ticketCacheService.get(10L)).thenReturn(cached);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用 + 断言：不可见按「不存在」返回 null（不泄露工单是否存在）
        assertNull(ticketService.getTicket(10L));
    }

    @Test
    public void testGetTicket_cacheHit_inScope_returnsTicket() {
        TicketDO cached = new TicketDO().setId(11L).setTicketNo("T202612260011")
                .setReporterId(3L).setReporterDeptId(OTHER_DEPT_ID).setAssigneeId(MY_USER_ID);
        when(ticketCacheService.get(11L)).thenReturn(cached);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用 + 断言：我处理的，可见
        TicketDO result = ticketService.getTicket(11L);
        assertNotNull(result);
        assertEquals(11L, result.getId());
    }

    @Test
    public void testGetTicket_noLoginUser_cacheHit_returnsTicket() {
        TicketDO cached = new TicketDO().setId(12L).setTicketNo("T202612260012")
                .setReporterId(3L).setReporterDeptId(OTHER_DEPT_ID);
        when(ticketCacheService.get(12L)).thenReturn(cached);

        // 调用 + 断言：系统上下文（无登录用户）不校验数据范围
        assertNotNull(ticketService.getTicket(12L));
    }

    // ========== 报表：租户级全量统计，不受工单三级可见范围影响（@DataPermission(enable = false)） ==========

    @Test
    public void testReportService_notFilteredByTicketDataScope() {
        insertTicket("T202612260001", 1L, MY_DEPT_ID, null);
        insertTicket("T202612260002", 3L, OTHER_DEPT_ID, null);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用：报表按租户全量统计，不因「我的」数据权限只剩 1 条
        assertEquals(2L, ticketReportService.getSummary().getTotalCount());
    }

    // ========== 内部路径 @DataPermission(enable = false)：写操作不按当前用户数据范围过滤 ==========

    @Test
    public void testUpdateTicketStatus_otherDeptTicket_notFilteredByDataScope() {
        // 场景：登录用户只有「我的」数据范围，但工单是别人提交、别人处理的（不在可见范围内）
        // 写路径（CAS 状态更新）是系统动作（@DataPermission(enable=false)），不应因为数据权限查不到工单
        TicketDO other = insertTicket("T202612260001", 3L, OTHER_DEPT_ID, 4L);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用
        ticketService.updateTicketStatus(other.getId(), TicketStatusEnum.NEW, TicketStatusEnum.PROCESSING);

        // 断言：状态被更新（没有被 null = null 过滤成「不存在」）
        // 注意：断言读库时当前线程仍挂着登录用户，selectById 会被数据权限过滤 → 用 executeIgnore 或在无登录用户下读
        SecurityContextHolder.clearContext();
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(),
                ticketMapper.selectById(other.getId()).getStatus());
    }

    @Test
    public void testAssign_otherDeptTicket_notFilteredByDataScope() {
        // 场景：有流程实例的工单 + 分派人不在工单的可见范围内（「我的」只有本人）；assignTicket 应正常走到流程校验
        // 这里只验证「校验工单存在且已启动流程」这一步没有被数据权限拦截：没有流程实例 → 抛 TICKET_FLOW_NOT_STARTED（而不是 TICKET_NOT_EXISTS）
        TicketDO other = insertTicket("T202612260002", 3L, OTHER_DEPT_ID, 4L);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用 + 断言：错误是「流程未启动」而不是「工单不存在」，说明 selectById 没有被数据权限过滤
        cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertServiceException(
                () -> ticketService.assignTicket(other.getId(), 5L, MY_USER_ID),
                cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_FLOW_NOT_STARTED);
    }

    @Test
    public void testDirectMapperSelectById_isFilteredByDataScope() {
        // 补充证据：没有 @DataPermission(enable=false) 的普通 Mapper 查询（BaseMapper#selectById）会被数据权限改写
        TicketDO other = insertTicket("T202612260003", 3L, OTHER_DEPT_ID, 4L);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用 + 断言：不可见的工单按 id 直查也查不到
        assertNull(ticketMapper.selectById(other.getId()));
    }

    @Test
    public void testGetTicket_dbPath_inScopeAndOutOfScope() {
        // 场景：缓存未命中（ticketCacheService.get 返回 null）时 getTicket 走 ticketCacheService.get，
        //       本用例直接让 mock 的缓存返回工单，覆盖 getTicket 的 Java 侧 isVisible 校验
        TicketDO mine = insertTicket("T202612260004", 1L, MY_DEPT_ID, null);
        TicketDO other = insertTicket("T202612260005", 3L, OTHER_DEPT_ID, 4L);
        when(ticketCacheService.get(mine.getId())).thenReturn(mine);
        when(ticketCacheService.get(other.getId())).thenReturn(other);
        loginAsAdmin(MY_USER_ID);
        when(permissionCommonApi.getDeptDataPermission(same(MY_USER_ID)))
                .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));

        // 调用 + 断言：可见的返回；不可见的按「不存在」返回 null
        assertNotNull(ticketService.getTicket(mine.getId()));
        assertNull(ticketService.getTicket(other.getId()));
    }

    // ========== 工具方法 ==========

    private void loginAsAdmin(Long userId) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, CollUtil.newArrayList()));
    }

    private TicketDO insertTicket(String ticketNo, Long reporterId, Long reporterDeptId, Long assigneeId) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle("标题-" + ticketNo)
                .setContent("内容").setPriority(TicketPriorityEnum.LOW.getPriority())
                .setStatus(TicketStatusEnum.NEW.getStatus()).setReporterId(reporterId)
                .setReporterDeptId(reporterDeptId).setAssigneeId(assigneeId).setSlaStatus(0);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);
        return ticket;
    }

}
