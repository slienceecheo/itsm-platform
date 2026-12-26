package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsMapper;
import cn.iocoder.yudao.module.itsm.framework.datapermission.ItsmTicketDataPermissionRule;
import org.dromara.easyes.core.biz.EsPageInfo;
import org.dromara.easyes.core.conditions.select.LambdaEsQueryWrapper;
import org.dromara.easyes.core.kernel.WrapperProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketSearchServiceEsImpl} 的单元测试类
 *
 * 没有真实 ES：mock {@link TicketEsMapper}，只验证 Service 层的契约——
 * 分页参数传递、EsPageInfo → PageResult&lt;TicketDO&gt; 转换、空结果处理、ping 的 fail-fast 语义。
 * ES 查询条件（DSL）的验证在 {@link TicketEsQueryBuilderTest}。
 */
public class TicketSearchServiceEsImplTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketSearchServiceEsImpl searchService;

    @Mock
    private TicketEsMapper ticketEsMapper;

    @AfterEach
    public void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    public void testSearch_convertResult() {
        // mock 数据：ES 返回 1 条
        TenantContextHolder.setTenantId(1L);
        TicketEsDO esDO = new TicketEsDO();
        esDO.setId(10L);
        esDO.setTicketNo("T202612260001");
        esDO.setTitle("登录失败");
        esDO.setContent("SSO 登录页白屏");
        esDO.setStatus(1);
        esDO.setPriority(2);
        EsPageInfo<TicketEsDO> page = new EsPageInfo<>(List.of(esDO));
        page.setTotal(1L);
        when(ticketEsMapper.pageQuery(any(), anyInt(), anyInt())).thenReturn(page);
        // 准备参数
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("登录");
        reqVO.setPageNo(1);
        reqVO.setPageSize(10);
        // 调用
        PageResult<TicketDO> result = searchService.search(reqVO);
        // 断言：EsPageInfo → PageResult<TicketDO> 转换正确
        assertEquals(1L, result.getTotal());
        assertEquals(1, result.getList().size());
        TicketDO ticket = result.getList().get(0);
        assertEquals(10L, ticket.getId());
        assertEquals("T202612260001", ticket.getTicketNo());
        assertEquals("登录失败", ticket.getTitle());
        assertEquals("SSO 登录页白屏", ticket.getContent());
        assertEquals(1, ticket.getStatus());
        assertEquals(2, ticket.getPriority());
        // 断言：分页参数正确透传
        verify(ticketEsMapper).pageQuery(any(), org.mockito.ArgumentMatchers.eq(1),
                org.mockito.ArgumentMatchers.eq(10));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSearch_pageSizeCappedAt200() {
        TenantContextHolder.setTenantId(1L);
        when(ticketEsMapper.pageQuery(any(), anyInt(), anyInt())).thenReturn(new EsPageInfo<>(Collections.emptyList()));
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setPageNo(1);
        reqVO.setPageSize(500);
        searchService.search(reqVO);
        ArgumentCaptor<Integer> sizeCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(ticketEsMapper).pageQuery(any(), anyInt(), sizeCaptor.capture());
        assertEquals(200, sizeCaptor.getValue());
    }

    @Test
    public void testSearch_nullPageReturnsEmpty() {
        TenantContextHolder.setTenantId(1L);
        when(ticketEsMapper.pageQuery(any(), anyInt(), anyInt())).thenReturn(null);
        PageResult<TicketDO> result = searchService.search(new TicketSearchReqVO());
        assertEquals(0L, result.getTotal());
        assertTrue(result.getList().isEmpty());
    }

    // ========== 租户保护（补 Task 7 评审 Important 项：ES 不能在无租户 / 忽略租户时返回全租户） ==========

    @Test
    public void testSearch_noTenantContext_throwsInsteadOfCrossTenant() {
        // 场景：TenantContextHolder.tenantId 为空 → 拒绝查询（db 路径由租户拦截器抛 NPE；ES 必须同样 fail fast）
        TenantContextHolder.clear();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> searchService.search(new TicketSearchReqVO()));
        verify(ticketEsMapper, never()).pageQuery(any(), anyInt(), anyInt());
    }

    @Test
    public void testSearch_tenantIgnore_throws() {
        // 场景：忽略租户（TenantContextHolder.ignore=true）→ ES 搜索同样拒绝，避免跨租户泄露
        TenantContextHolder.setTenantId(1L);
        TenantContextHolder.setIgnore(true);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> searchService.search(new TicketSearchReqVO()));
        verify(ticketEsMapper, never()).pageQuery(any(), anyInt(), anyInt());
    }

    // ========== ping（fail fast 探测） ==========

    @Test
    @SuppressWarnings("unchecked")
    public void testSearch_dataScope_self_passedIntoEsDsl() {
        // 场景：登录用户只有「我的」权限 → 搜索 DSL 必须带 (reporterId = me OR assigneeId = me)，不能绕过数据权限
        TenantContextHolder.setTenantId(1L);
        LoginUser loginUser = new LoginUser();
        loginUser.setId(77L);
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, Collections.emptyList()));
        try {
            PermissionCommonApi permissionApi = mock(PermissionCommonApi.class);
            when(permissionApi.getDeptDataPermission(77L))
                    .thenReturn(new DeptDataPermissionRespDTO().setSelf(true));
            ItsmTicketDataPermissionRule rule = new ItsmTicketDataPermissionRule(permissionApi);
            ReflectionTestUtils.setField(searchService, "dataPermissionRuleProvider",
                    new StaticListableBeanFactory(Map.of("rule", rule))
                            .getBeanProvider(ItsmTicketDataPermissionRule.class));
            when(ticketEsMapper.pageQuery(any(), anyInt(), anyInt()))
                    .thenReturn(new EsPageInfo<>(Collections.emptyList()));

            searchService.search(new TicketSearchReqVO());

            ArgumentCaptor<LambdaEsQueryWrapper<TicketEsDO>> captor = ArgumentCaptor.forClass(LambdaEsQueryWrapper.class);
            verify(ticketEsMapper).pageQuery(captor.capture(), anyInt(), anyInt());
            String dsl = WrapperProcessor.buildSearchBuilder(captor.getValue(), TicketEsDO.class)
                    .build().query().toString();
            assertTrue(dsl.contains("reporterId") && dsl.contains("assigneeId")
                    && dsl.contains("77"), "DSL 应包含「我的」可见范围条件，实际：" + dsl);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    public void testPing_esReachable() {
        when(ticketEsMapper.existsIndex(anyString())).thenReturn(true);
        assertTrue(searchService.ping());
    }

    @Test
    public void testPing_indexNotExistsStillReachable() {
        // 索引不存在（首次启动）但 ES 可达：existsIndex 返回 false 不抛异常 → 视为可达
        when(ticketEsMapper.existsIndex("itsm_ticket")).thenReturn(false);
        assertTrue(searchService.ping());
    }

    @Test
    public void testPing_esUnreachable() {
        when(ticketEsMapper.existsIndex(anyString())).thenThrow(new RuntimeException("Connection refused"));
        assertFalse(searchService.ping());
    }

}
