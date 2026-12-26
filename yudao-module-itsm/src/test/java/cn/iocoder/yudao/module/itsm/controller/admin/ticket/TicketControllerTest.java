package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.idempotent.core.annotation.Idempotent;
import cn.iocoder.yudao.framework.idempotent.core.keyresolver.impl.UserIdempotentKeyResolver;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketUpdateStatusReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.test.core.util.RandomUtils.randomPojo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketController} 的单元测试类
 *
 * 说明：这里只测「接口约定」（URL、权限、幂等注解、转换为 VO、登录用户透传），
 * 业务逻辑在 {@link cn.iocoder.yudao.module.itsm.service.ticket.TicketServiceTest} 覆盖。
 */
public class TicketControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketController ticketController;

    @Mock
    private TicketService ticketService;

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ========== 接口约定（URL / 权限 / 幂等） ==========

    @Test
    public void testRequestMapping() {
        assertEquals("/itsm/ticket", TicketController.class.getAnnotation(RequestMapping.class).value()[0]);
    }

    @Test
    public void testCreateTicket_contract() throws NoSuchMethodException {
        Method method = TicketController.class.getMethod("createTicket", TicketCreateReqVO.class);
        // 断言 URL
        assertEquals("/create", method.getAnnotation(PostMapping.class).value()[0]);
        // 断言权限
        assertEquals("@ss.hasPermission('itsm:ticket:create')",
                method.getAnnotation(PreAuthorize.class).value());
        // 断言幂等注解（基座 @Idempotent，不自研）
        Idempotent idempotent = method.getAnnotation(Idempotent.class);
        assertNotNull(idempotent);
        assertEquals(UserIdempotentKeyResolver.class, idempotent.keyResolver());
    }

    @Test
    public void testGetTicketPage_contract() throws NoSuchMethodException {
        Method method = TicketController.class.getMethod("getTicketPage", TicketPageReqVO.class);
        assertEquals("/page", method.getAnnotation(GetMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:query')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testGetTicket_contract() throws NoSuchMethodException {
        Method method = TicketController.class.getMethod("getTicket", Long.class);
        assertEquals("/get", method.getAnnotation(GetMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:query')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testUpdateTicketStatus_contract() throws NoSuchMethodException {
        Method method = TicketController.class.getMethod("updateTicketStatus", TicketUpdateStatusReqVO.class);
        assertEquals("/update-status", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:update')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    // ========== 行为 ==========

    @Test
    public void testCreateTicket_success() {
        // mock 数据：当前登录用户（id=1，部门 100）
        login(1L, 100L);
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("登录失败").setPriority(2);
        when(ticketService.createTicket(1L, 100L, reqVO)).thenReturn(10L);
        // 调用
        CommonResult<Long> result = ticketController.createTicket(reqVO);
        // 断言
        assertEquals(0, result.getCode());
        assertEquals(10L, result.getData());
        verify(ticketService).createTicket(eq(1L), eq(100L), eq(reqVO));
    }

    @Test
    public void testCreateTicket_notLogin() {
        // 场景：未登录（单测无 SecurityContext）时透传 null，由 Service/DB 层兜底
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("登录失败").setPriority(2);
        when(ticketService.createTicket(null, null, reqVO)).thenReturn(10L);
        // 调用
        CommonResult<Long> result = ticketController.createTicket(reqVO);
        // 断言
        assertEquals(10L, result.getData());
        verify(ticketService).createTicket(null, null, reqVO);
    }

    @Test
    public void testGetTicketPage_success() {
        // mock 数据
        TicketDO ticket = randomPojo(TicketDO.class, o -> o.setId(10L).setTicketNo("T202612260001"));
        TicketPageReqVO pageReqVO = new TicketPageReqVO();
        pageReqVO.setPageNo(1);
        pageReqVO.setPageSize(10);
        when(ticketService.getTicketPage(pageReqVO)).thenReturn(new PageResult<>(List.of(ticket), 1L));
        // 调用
        CommonResult<PageResult<TicketRespVO>> result = ticketController.getTicketPage(pageReqVO);
        // 断言：DO -> VO
        assertEquals(0, result.getCode());
        assertEquals(1L, result.getData().getTotal());
        assertEquals(1, result.getData().getList().size());
        assertEquals(10L, result.getData().getList().get(0).getId());
        assertEquals("T202612260001", result.getData().getList().get(0).getTicketNo());
    }

    @Test
    public void testGetTicketPage_empty() {
        // mock 数据
        TicketPageReqVO pageReqVO = new TicketPageReqVO();
        pageReqVO.setPageNo(1);
        pageReqVO.setPageSize(10);
        when(ticketService.getTicketPage(pageReqVO)).thenReturn(new PageResult<>(Collections.emptyList(), 0L));
        // 调用
        CommonResult<PageResult<TicketRespVO>> result = ticketController.getTicketPage(pageReqVO);
        // 断言
        assertEquals(0L, result.getData().getTotal());
        assertTrue(result.getData().getList().isEmpty());
    }

    @Test
    public void testGetTicket_success() {
        // mock 数据
        TicketDO ticket = randomPojo(TicketDO.class, o -> o.setId(10L).setStatus(TicketStatusEnum.NEW.getStatus()));
        when(ticketService.getTicket(10L)).thenReturn(ticket);
        // 调用
        CommonResult<TicketRespVO> result = ticketController.getTicket(10L);
        // 断言
        assertEquals(10L, result.getData().getId());
        assertEquals(TicketStatusEnum.NEW.getStatus(), result.getData().getStatus());
    }

    @Test
    public void testGetTicket_notExists() {
        // mock 数据
        when(ticketService.getTicket(10L)).thenReturn(null);
        // 调用
        CommonResult<TicketRespVO> result = ticketController.getTicket(10L);
        // 断言：不存在时返回 null（对齐 UserController 的 get 语义）
        assertNull(result.getData());
    }

    @Test
    public void testUpdateTicketStatus_success() {
        // 准备参数
        TicketUpdateStatusReqVO reqVO = new TicketUpdateStatusReqVO().setId(10L)
                .setFrom(TicketStatusEnum.ASSIGNED.getStatus())
                .setTo(TicketStatusEnum.PROCESSING.getStatus());
        // 调用
        CommonResult<Boolean> result = ticketController.updateTicketStatus(reqVO);
        // 断言：Integer -> 枚举 转换正确
        assertEquals(true, result.getData());
        verify(ticketService).updateTicketStatus(10L, TicketStatusEnum.ASSIGNED, TicketStatusEnum.PROCESSING);
    }

    @Test
    public void testUpdateTicketStatus_convertEnum() {
        // 准备参数：全部 5 个状态值都会被转换（循环内每次调用 Controller，逐次校验）
        TicketUpdateStatusReqVO reqVO = new TicketUpdateStatusReqVO();
        for (TicketStatusEnum status : TicketStatusEnum.values()) {
            reqVO.setId(10L).setFrom(TicketStatusEnum.NEW.getStatus()).setTo(status.getStatus());
            // 调用
            ticketController.updateTicketStatus(reqVO);
        }
        // 断言：Controller 被调用 5 次，Integer 都被正确转换为对应枚举
        ArgumentCaptor<TicketStatusEnum> fromCaptor = ArgumentCaptor.forClass(TicketStatusEnum.class);
        ArgumentCaptor<TicketStatusEnum> toCaptor = ArgumentCaptor.forClass(TicketStatusEnum.class);
        verify(ticketService, times(TicketStatusEnum.values().length))
                .updateTicketStatus(eq(10L), fromCaptor.capture(), toCaptor.capture());
        assertEquals(TicketStatusEnum.values().length, fromCaptor.getAllValues().size());
        for (int i = 0; i < TicketStatusEnum.values().length; i++) {
            assertEquals(TicketStatusEnum.NEW, fromCaptor.getAllValues().get(i));
            assertEquals(TicketStatusEnum.values()[i], toCaptor.getAllValues().get(i));
        }
    }

    // ========== 工具方法 ==========

    private static void login(Long userId, Long deptId) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        loginUser.setInfo(Map.of(LoginUser.INFO_KEY_DEPT_ID, String.valueOf(deptId)));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, Collections.emptyList()));
    }

}
