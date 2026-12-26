package cn.iocoder.yudao.module.itsm.framework.datapermission;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockedStatic;

import java.util.Set;

import static cn.iocoder.yudao.framework.test.core.util.RandomUtils.randomPojo;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ItsmTicketDataPermissionRule} 的单元测试
 *
 * 断言口径（设计文档 §6.7）：
 * <ul>
 *     <li>「全部」= 无限制（返回 null，不拼接条件）；</li>
 *     <li>「我的」= {@code reporter_id = me OR assignee_id = me}；</li>
 *     <li>「我部门」= {@code reporter_dept_id IN (myDeptTree)}（建单时快照）；</li>
 *     <li>两者同时存在 = OR；都没有 = {@code null = null}（查不到任何数据）；</li>
 *     <li>无登录用户（定时任务 / Flowable 事件 / 事件消费者）= 不拼条件（系统上下文看全部）。</li>
 * </ul>
 */
public class ItsmTicketDataPermissionRuleTest extends BaseMockitoUnitTest {

    private ItsmTicketDataPermissionRule rule;

    @Mock
    private PermissionCommonApi permissionApi;

    @BeforeEach
    public void setUp() {
        rule = new ItsmTicketDataPermissionRule(permissionApi);
    }

    @Test
    public void testGetTableNames() {
        assertTrue(rule.getTableNames().contains("itsm_ticket"));
        // 只接管工单主表；分类 / SLA 规则 / 评论 / 附件等表不在这里过滤
        assertFalse(rule.getTableNames().contains("itsm_sla_rule"));
    }

    @Test // 无登录用户：定时任务 / Flowable 监听器 / 事件消费者 → 系统上下文，不加条件
    public void testGetExpression_noLoginUser() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(null);
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", new Alias("t"));
            // 断言
            assertNull(expression);
        }
    }

    @Test // 非 ADMIN 类型（member 等）：不走管理端数据权限
    public void testGetExpression_notAdminUser() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = randomPojo(LoginUser.class, o -> o.setId(1L).setUserType(UserTypeEnum.MEMBER.getValue()));
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", new Alias("t"));
            // 断言
            assertNull(expression);
        }
    }

    @Test // 「全部」：无限制
    public void testGetExpression_all() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            DeptDataPermissionRespDTO scope = new DeptDataPermissionRespDTO().setAll(true);
            when(permissionApi.getDeptDataPermission(same(1L))).thenReturn(scope);
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", new Alias("t"));
            // 断言：无限制，且 DTO 被缓存到 LoginUser 上下文（同一请求只查一次）
            assertNull(expression);
            assertSame(scope, loginUser.getContext(ItsmTicketDataPermissionRule.CONTEXT_KEY,
                    DeptDataPermissionRespDTO.class));
        }
    }

    @Test // 「我的」：reporter_id = me OR assignee_id = me
    public void testGetExpression_self() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            when(permissionApi.getDeptDataPermission(same(1L)))
                    .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", new Alias("t"));
            // 断言
            assertSameExpression("(t.reporter_id = 1 OR t.assignee_id = 1)", expression);
        }
    }

    @Test // 「我部门」：reporter_dept_id IN (...)
    public void testGetExpression_dept() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            when(permissionApi.getDeptDataPermission(same(1L)))
                    .thenReturn(new DeptDataPermissionRespDTO().setDeptIds(CollUtil.newLinkedHashSet(10L, 20L)));
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", new Alias("t"));
            // 断言：单条件不额外包括号
            assertSameExpression("t.reporter_dept_id IN (10, 20)", expression);
        }
    }

    @Test // 「我部门」+「我的」：OR
    public void testGetExpression_deptAndSelf() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            when(permissionApi.getDeptDataPermission(same(1L))).thenReturn(new DeptDataPermissionRespDTO()
                    .setDeptIds(CollUtil.newLinkedHashSet(10L, 20L)).setSelf(true));
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", new Alias("t"));
            // 断言：三个叶子条件 OR，整体带括号（避免与外层 status / 租户条件串成错误的优先级）
            assertSameExpression("(t.reporter_dept_id IN (10, 20) OR t.reporter_id = 1 OR t.assignee_id = 1)",
                    expression);
        }
    }

    @Test // 无表别名
    public void testGetExpression_noAlias() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            when(permissionApi.getDeptDataPermission(same(1L)))
                    .thenReturn(new DeptDataPermissionRespDTO().setDeptIds(Set.of(10L)));
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", null);
            // 断言：用表名限定列，避免子查询 / join 歧义
            assertSameExpression("itsm_ticket.reporter_dept_id IN (10)", expression);
        }
    }

    @Test // 既不能看部门、又不能看自己 → 100% 无权限
    public void testGetExpression_noPermission() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            when(permissionApi.getDeptDataPermission(same(1L))).thenReturn(new DeptDataPermissionRespDTO());
            // 调用
            Expression expression = rule.getExpression("itsm_ticket", new Alias("t"));
            // 断言：WHERE null = null，保证返回空集（与基座 DeptDataPermissionRule 一致）
            assertSameExpression("null = null", expression);
        }
    }

    @Test // 权限 API 返回 null：与基座一致，抛 NPE 快速失败（不静默放行）
    public void testGetExpression_apiReturnNull() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            when(permissionApi.getDeptDataPermission(same(1L))).thenReturn(null);
            // 调用
            NullPointerException exception = assertThrows(NullPointerException.class,
                    () -> rule.getExpression("itsm_ticket", new Alias("t")));
            // 断言
            assertTrue(exception.getMessage().contains("未返回数据权限"));
        }
    }

    @Test // 同一请求内多次生成条件，只调用一次权限 API（LoginUser 上下文缓存）
    public void testGetExpression_contextCached() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            LoginUser loginUser = adminLoginUser(1L);
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(loginUser);
            when(permissionApi.getDeptDataPermission(same(1L)))
                    .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));
            // 调用：两次（模拟同一次请求里多条 SQL：延迟关联的外层 + 内层）
            rule.getExpression("itsm_ticket", new Alias("t"));
            rule.getExpression("itsm_ticket", new Alias("sub"));
            // 断言
            verify(permissionApi, times(1)).getDeptDataPermission(same(1L));
        }
    }

    // ========== isVisible：缓存 / ES 路径的显式校验（与 SQL 条件同一口径） ==========

    @Test
    public void testIsVisible_noLoginUser() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(null);
            // 调用 + 断言：系统上下文不限制
            assertTrue(rule.isVisible(buildTicket(1L, 100L, null)));
        }
    }

    @Test
    public void testIsVisible_all() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(adminLoginUser(1L));
            when(permissionApi.getDeptDataPermission(same(1L)))
                    .thenReturn(new DeptDataPermissionRespDTO().setAll(true));
            // 调用 + 断言
            assertTrue(rule.isVisible(buildTicket(999L, 999L, null)));
        }
    }

    @Test
    public void testIsVisible_self() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(adminLoginUser(1L));
            when(permissionApi.getDeptDataPermission(same(1L)))
                    .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));
            // 调用 + 断言：我提交的 / 我处理的可见，其它不可见
            assertTrue(rule.isVisible(buildTicket(1L, 100L, 200L)));
            assertTrue(rule.isVisible(buildTicket(2L, 100L, 1L)));
            assertFalse(rule.isVisible(buildTicket(2L, 100L, 3L)));
        }
    }

    @Test
    public void testIsVisible_self_nullUserId_notGranted() {
        // 与 SQL 分支 buildUserColumnExpression 对齐：登录用户编号为 null 时，「我的」维度不授权
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(adminLoginUser(null));
            when(permissionApi.getDeptDataPermission(same(null)))
                    .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));
            // 调用 + 断言：工单 reporterId / assigneeId 也是 null 时也不能因 Objects.equals(null, null) 放行
            assertFalse(rule.isVisible(buildTicket(null, null, null)));
            assertFalse(rule.isVisible(buildTicket(1L, 100L, 200L)));
        }
    }

    @Test
    public void testIsVisible_dept() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(adminLoginUser(1L));
            when(permissionApi.getDeptDataPermission(same(1L)))
                    .thenReturn(new DeptDataPermissionRespDTO().setDeptIds(CollUtil.newLinkedHashSet(10L, 20L)));
            // 调用 + 断言：建单时快照的 reporter_dept_id 命中即可见
            assertTrue(rule.isVisible(buildTicket(2L, 20L, 3L)));
            assertFalse(rule.isVisible(buildTicket(2L, 30L, 3L)));
            // 边界：无部门快照 → 不可见（IN 条件不会命中 null）
            assertFalse(rule.isVisible(buildTicket(2L, null, 3L)));
        }
    }

    @Test
    public void testIsVisible_noPermission() {
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(adminLoginUser(1L));
            when(permissionApi.getDeptDataPermission(same(1L))).thenReturn(new DeptDataPermissionRespDTO());
            // 调用 + 断言
            assertFalse(rule.isVisible(buildTicket(1L, 100L, 1L)));
        }
    }

    @Test // 当前用户数据范围：无登录用户 / 非管理员返回 null（不过滤），否则返回 DTO（含「无权限」的空 DTO）
    public void testGetCurrentUserScope() {
        // 1. 无登录用户
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(null);
            assertNull(rule.getCurrentUserScope());
        }
        // 2. 管理员，权限为空（调用方需要按「无权限」处理成 match nothing，而不是不过滤）
        try (MockedStatic<SecurityFrameworkUtils> securityMock = mockStatic(SecurityFrameworkUtils.class)) {
            securityMock.when(SecurityFrameworkUtils::getLoginUser).thenReturn(adminLoginUser(1L));
            when(permissionApi.getDeptDataPermission(same(1L))).thenReturn(new DeptDataPermissionRespDTO());
            DeptDataPermissionRespDTO scope = rule.getCurrentUserScope();
            assertSame(false, scope.getAll());
            assertSame(false, scope.getSelf());
            assertTrue(scope.getDeptIds().isEmpty());
        }
    }

    // ========== 工具方法 ==========

    private static LoginUser adminLoginUser(Long id) {
        return randomPojo(LoginUser.class, o -> o.setId(id).setUserType(UserTypeEnum.ADMIN.getValue()));
    }

    private static TicketDO buildTicket(Long reporterId, Long reporterDeptId, Long assigneeId) {
        return new TicketDO().setId(10L).setReporterId(reporterId)
                .setReporterDeptId(reporterDeptId).setAssigneeId(assigneeId);
    }

    private static void assertSameExpression(String expected, Expression expression) {
        assertTrue(expression != null, "表达式不应为空");
        org.junit.jupiter.api.Assertions.assertEquals(expected, expression.toString());
    }

}
