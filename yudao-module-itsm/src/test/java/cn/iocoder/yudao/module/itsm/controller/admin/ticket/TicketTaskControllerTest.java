package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketAssignReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketRejectReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketTaskReqVO;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * {@link TicketTaskController} 的单元测试类
 *
 * 说明：这里只测「接口约定」（URL、权限、登录用户透传），流程推进由
 * {@link cn.iocoder.yudao.module.itsm.service.ticket.TicketTaskFlowTest} 覆盖。
 */
public class TicketTaskControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketTaskController ticketTaskController;

    @Mock
    private TicketService ticketService;

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ========== 接口约定（URL / 权限） ==========

    @Test
    public void testRequestMapping() {
        assertEquals("/itsm/ticket", TicketTaskController.class.getAnnotation(RequestMapping.class).value()[0]);
    }

    @Test
    public void testAssignTicket_contract() throws NoSuchMethodException {
        Method method = TicketTaskController.class.getMethod("assignTicket", TicketAssignReqVO.class);
        assertEquals("/assign", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:update')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testAcceptTicket_contract() throws NoSuchMethodException {
        Method method = TicketTaskController.class.getMethod("acceptTicket", TicketTaskReqVO.class);
        assertEquals("/accept", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:update')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testCompleteTicket_contract() throws NoSuchMethodException {
        Method method = TicketTaskController.class.getMethod("completeTicket", TicketTaskReqVO.class);
        assertEquals("/complete", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:update')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testApproveAcceptance_contract() throws NoSuchMethodException {
        Method method = TicketTaskController.class.getMethod("approveAcceptance", TicketTaskReqVO.class);
        assertEquals("/acceptance", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:update')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testRejectAcceptance_contract() throws NoSuchMethodException {
        Method method = TicketTaskController.class.getMethod("rejectAcceptance", TicketRejectReqVO.class);
        assertEquals("/reject-acceptance", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:update')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testRejectAssignment_contract() throws NoSuchMethodException {
        Method method = TicketTaskController.class.getMethod("rejectAssignment", TicketRejectReqVO.class);
        assertEquals("/reject-assignment", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:ticket:update')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    // ========== 行为：登录用户透传 ==========

    @Test
    public void testAssignTicket_success() {
        login(2L);
        TicketAssignReqVO reqVO = new TicketAssignReqVO().setId(10L).setAssigneeId(3L);
        // 调用
        CommonResult<Boolean> result = ticketTaskController.assignTicket(reqVO);
        // 断言：操作人 = 当前登录用户，处理人 = 请求参数
        assertEquals(true, result.getData());
        verify(ticketService).assignTicket(10L, 3L, 2L);
    }

    @Test
    public void testAcceptTicket_success() {
        login(3L);
        CommonResult<Boolean> result = ticketTaskController.acceptTicket(new TicketTaskReqVO().setId(10L));
        assertEquals(true, result.getData());
        verify(ticketService).acceptTicket(10L, 3L);
    }

    @Test
    public void testCompleteTicket_success() {
        login(3L);
        CommonResult<Boolean> result = ticketTaskController.completeTicket(new TicketTaskReqVO().setId(10L));
        assertEquals(true, result.getData());
        verify(ticketService).completeTicket(10L, 3L);
    }

    @Test
    public void testApproveAcceptance_success() {
        login(1L);
        CommonResult<Boolean> result = ticketTaskController.approveAcceptance(new TicketTaskReqVO().setId(10L));
        assertEquals(true, result.getData());
        verify(ticketService).approveAcceptance(10L, 1L);
    }

    @Test
    public void testRejectAcceptance_success() {
        login(1L);
        TicketRejectReqVO reqVO = new TicketRejectReqVO().setId(10L).setReason("未修好");
        CommonResult<Boolean> result = ticketTaskController.rejectAcceptance(reqVO);
        assertEquals(true, result.getData());
        verify(ticketService).rejectAcceptance(10L, 1L, "未修好");
    }

    @Test
    public void testRejectAssignment_success() {
        login(3L);
        TicketRejectReqVO reqVO = new TicketRejectReqVO().setId(10L).setReason("需要重新分派");
        CommonResult<Boolean> result = ticketTaskController.rejectAssignment(reqVO);
        assertEquals(true, result.getData());
        verify(ticketService).rejectAssignment(10L, 3L, "需要重新分派");
    }

    @Test
    public void testNotLogin_passNullUserId() {
        // 场景：未登录（单测无 SecurityContext）时透传 null，由 Service/基座兜底
        ticketTaskController.acceptTicket(new TicketTaskReqVO().setId(10L));
        verify(ticketService).acceptTicket(eq(10L), eq(null));
    }

    @Test
    public void testAcceptTicket_doesNotCallOtherActions() {
        // 场景：接单接口不能误推进流程——只调 acceptTicket，其它流转方法不应被调用
        login(3L);
        ticketTaskController.acceptTicket(new TicketTaskReqVO().setId(10L));
        verify(ticketService).acceptTicket(10L, 3L);
        verify(ticketService, never()).completeTicket(any(), any());
        verify(ticketService, never()).approveAcceptance(any(), any());
    }

    // ========== 工具方法 ==========

    private static void login(Long userId) {
        LoginUser loginUser = new LoginUser();
        loginUser.setId(userId);
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        loginUser.setInfo(Map.of(LoginUser.INFO_KEY_DEPT_ID, "100"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, Collections.emptyList()));
    }

}
