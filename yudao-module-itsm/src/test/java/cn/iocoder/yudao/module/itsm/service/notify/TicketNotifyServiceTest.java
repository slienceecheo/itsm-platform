package cn.iocoder.yudao.module.itsm.service.notify;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.system.service.notify.NotifySendService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketNotifyServiceImpl} 的单元测试类
 *
 * 覆盖 brief 要求的四个模板中的两个工单事件模板（itsm_ticket_assigned / itsm_ticket_rejected），
 * mock 基座 {@link NotifySendService} 断言：接收人、模板编码、模板参数、失败吞异常、无接收人跳过。
 * SLA 的两个模板由 Task 6 的 {@code SlaNotifierImplTest} 覆盖。
 */
public class TicketNotifyServiceTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketNotifyServiceImpl notifyService;

    @Mock
    private NotifySendService notifySendService;

    // ========== notifyTicketAssigned ==========

    @Test
    public void testNotifyTicketAssigned_success() {
        // mock 数据：已分派给 200 的工单
        TicketDO ticket = buildTicket(10L, 200L);

        // 调用
        notifyService.notifyTicketAssigned(ticket);

        // 断言：发给处理人 200，模板 itsm_ticket_assigned，调用一次
        ArgumentCaptor<Map<String, Object>> paramsCaptor = captureParams();
        verify(notifySendService, times(1)).sendSingleNotifyToAdmin(eq(200L), eq("itsm_ticket_assigned"),
                paramsCaptor.capture());
        Map<String, Object> params = paramsCaptor.getValue();
        assertEquals("10", params.get("ticketId"));
        assertEquals("T202612260001", params.get("ticketNo"));
        assertEquals("登录失败", params.get("title"));
        assertEquals("4", params.get("priority"));
        assertEquals("紧急", params.get("priorityName"));
    }

    @Test
    public void testNotifyTicketAssigned_noAssignee_skipped() {
        // 场景：工单还没分派处理人 → 不发送
        notifyService.notifyTicketAssigned(buildTicket(10L, null));
        verify(notifySendService, never()).sendSingleNotifyToAdmin(any(), anyString(), anyMap());
    }

    @Test
    public void testNotifyTicketAssigned_nullTicket_skipped() {
        notifyService.notifyTicketAssigned(null);
        notifyService.notifyTicketAssigned(new TicketDO());
        verify(notifySendService, never()).sendSingleNotifyToAdmin(any(), anyString(), anyMap());
    }

    @Test
    public void testNotifyTicketAssigned_sendFailed_swallowed() {
        // 场景：站内信模板还没初始化 → NotifySendService 抛 ServiceException(NOTIFY_TEMPLATE_NOT_EXISTS)
        when(notifySendService.sendSingleNotifyToAdmin(eq(200L), eq("itsm_ticket_assigned"), anyMap()))
                .thenThrow(new RuntimeException("NOTIFY_TEMPLATE_NOT_EXISTS"));

        // 调用：不抛异常（通知是旁路，不能让分派失败）
        notifyService.notifyTicketAssigned(buildTicket(10L, 200L));

        // 断言：确实尝试发送过
        verify(notifySendService).sendSingleNotifyToAdmin(eq(200L), eq("itsm_ticket_assigned"), anyMap());
    }

    // ========== notifyTicketRejected ==========

    @Test
    public void testNotifyTicketRejected_acceptanceRejected_toAssignee() {
        // 场景：验收驳回（处理人还在）→ 通知处理人 200，带退回原因
        TicketDO ticket = buildTicket(10L, 200L);

        // 调用
        notifyService.notifyTicketRejected(ticket, "问题未解决");

        // 断言
        ArgumentCaptor<Map<String, Object>> paramsCaptor = captureParams();
        verify(notifySendService, times(1)).sendSingleNotifyToAdmin(eq(200L), eq("itsm_ticket_rejected"),
                paramsCaptor.capture());
        Map<String, Object> params = paramsCaptor.getValue();
        assertEquals("10", params.get("ticketId"));
        assertEquals("T202612260001", params.get("ticketNo"));
        assertEquals("登录失败", params.get("title"));
        assertEquals("4", params.get("priority"));
        assertEquals("紧急", params.get("priorityName"));
        assertEquals("问题未解决", params.get("reason"));
    }

    @Test
    public void testNotifyTicketRejected_assignmentRejected_toReporter() {
        // 场景：处理人退回分派节点（assignee 已被清空）→ 通知提交人 1
        TicketDO ticket = buildTicket(10L, null);

        // 调用
        notifyService.notifyTicketRejected(ticket, "不是我的问题");

        // 断言：只通知提交人（不是处理人），原因透传
        verify(notifySendService, times(1)).sendSingleNotifyToAdmin(eq(1L), eq("itsm_ticket_rejected"), anyMap());
        verify(notifySendService, never()).sendSingleNotifyToAdmin(eq(200L), anyString(), anyMap());
    }

    @Test
    public void testNotifyTicketRejected_nullReason_emptyString() {
        // 场景：不传原因 → 模板参数 reason 为空串（不能是 null，否则基座 validateTemplateParams 报参数缺失）
        notifyService.notifyTicketRejected(buildTicket(10L, 200L));
        ArgumentCaptor<Map<String, Object>> paramsCaptor = captureParams();
        verify(notifySendService).sendSingleNotifyToAdmin(eq(200L), eq("itsm_ticket_rejected"),
                paramsCaptor.capture());
        assertFalse(paramsCaptor.getValue().get("reason") == null);
        assertEquals("", paramsCaptor.getValue().get("reason"));
    }

    @Test
    public void testNotifyTicketRejected_noRecipient_skipped() {
        // 场景：既没有处理人也没有提交人 → 不发送
        TicketDO ticket = buildTicket(10L, null).setReporterId(null);
        notifyService.notifyTicketRejected(ticket, "原因");
        verify(notifySendService, never()).sendSingleNotifyToAdmin(any(), anyString(), anyMap());
    }

    @Test
    public void testNotifyTicketRejected_sendFailed_swallowed() {
        when(notifySendService.sendSingleNotifyToAdmin(eq(200L), eq("itsm_ticket_rejected"), anyMap()))
                .thenThrow(new RuntimeException("NOTIFY_TEMPLATE_NOT_EXISTS"));
        // 调用不抛异常
        notifyService.notifyTicketRejected(buildTicket(10L, 200L), "原因");
        verify(notifySendService).sendSingleNotifyToAdmin(eq(200L), eq("itsm_ticket_rejected"), anyMap());
    }

    // ========== 工具方法 ==========

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Map<String, Object>> captureParams() {
        return ArgumentCaptor.forClass(Map.class);
    }

    private static TicketDO buildTicket(Long id, Long assigneeId) {
        return new TicketDO().setId(id).setTicketNo("T202612260001").setTitle("登录失败")
                .setPriority(4).setStatus(1).setReporterId(1L).setAssigneeId(assigneeId);
    }

}
