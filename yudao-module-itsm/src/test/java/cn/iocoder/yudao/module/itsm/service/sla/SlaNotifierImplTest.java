package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.dept.dto.DeptRespDTO;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import cn.iocoder.yudao.module.system.service.notify.NotifySendService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SlaNotifierImpl} 的单元测试类
 *
 * 覆盖设计文档 §6.4：超时通知处理人 + 处理人部门负责人；未分派时通知提交人 + 提交人部门负责人；不改派。
 */
public class SlaNotifierImplTest extends BaseMockitoUnitTest {

    private static final LocalDateTime DUE_TIME = LocalDateTime.of(2026, 12, 26, 12, 0);

    @InjectMocks
    private SlaNotifierImpl slaNotifier;

    @Mock
    private AdminUserApi adminUserApi;
    @Mock
    private DeptApi deptApi;
    @Mock
    private NotifySendService notifySendService;

    @Test
    public void testNotify_overdue_assigneeAndDeptLeader() {
        // mock 数据：工单已分派给 200（部门 300，部门负责人 400）
        TicketDO ticket = buildTicket(10L, 200L);
        when(adminUserApi.getUser(200L)).thenReturn(new AdminUserRespDTO().setId(200L).setDeptId(300L));
        when(deptApi.getDept(300L)).thenReturn(new DeptRespDTO().setId(300L).setLeaderUserId(400L));

        // 调用
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言：通知处理人 200 + 部门负责人 400，模板为 itsm_sla_overdue
        ArgumentCaptor<Long> userIdCaptor = ArgumentCaptor.forClass(Long.class);
        verify(notifySendService, times(2)).sendSingleNotifyToAdmin(userIdCaptor.capture(),
                eq("itsm_sla_overdue"), anyMap());
        assertEquals(List.of(200L, 400L), userIdCaptor.getAllValues());
        // 断言：模板参数
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> paramsCaptor = ArgumentCaptor.forClass(Map.class);
        verify(notifySendService, times(2)).sendSingleNotifyToAdmin(any(), eq("itsm_sla_overdue"), paramsCaptor.capture());
        Map<String, Object> params = paramsCaptor.getAllValues().get(0);
        assertEquals("10", params.get("ticketId"));
        assertEquals("T202612260001", params.get("ticketNo"));
        assertEquals("登录失败", params.get("title"));
        assertEquals("4", params.get("priority"));
        assertEquals(DUE_TIME.toString(), params.get("slaDueTime"));
        assertEquals("overdue", params.get("level"));
    }

    @Test
    public void testNotify_warning_assigneeIsLeader_sentOnce() {
        // 场景：处理人 200 恰好就是部门负责人 → 同一人只发 1 条
        TicketDO ticket = buildTicket(10L, 200L);
        when(adminUserApi.getUser(200L)).thenReturn(new AdminUserRespDTO().setId(200L).setDeptId(300L));
        when(deptApi.getDept(300L)).thenReturn(new DeptRespDTO().setId(300L).setLeaderUserId(200L));

        // 调用
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.WARNING);

        // 断言
        verify(notifySendService, times(1)).sendSingleNotifyToAdmin(eq(200L), eq("itsm_sla_warning"), anyMap());
        verify(notifySendService, never()).sendSingleNotifyToAdmin(eq(400L), anyString(), anyMap());
    }

    @Test
    public void testNotify_unassigned_reporterAndReporterDeptLeader() {
        // 场景：还没分派处理人（assigneeId 为空）→ 通知提交人 1 + 提交人部门 100 的负责人 500
        TicketDO ticket = buildTicket(11L, null);
        when(deptApi.getDept(100L)).thenReturn(new DeptRespDTO().setId(100L).setLeaderUserId(500L));

        // 调用
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言
        ArgumentCaptor<Long> userIdCaptor = ArgumentCaptor.forClass(Long.class);
        verify(notifySendService, times(2)).sendSingleNotifyToAdmin(userIdCaptor.capture(),
                eq("itsm_sla_overdue"), anyMap());
        assertEquals(List.of(1L, 500L), userIdCaptor.getAllValues());
        verify(adminUserApi, never()).getUser(any());
    }

    @Test
    public void testNotify_deptLeaderMissing_onlyAssignee() {
        // 场景：部门没有负责人（leaderUserId 为空）→ 只通知处理人
        TicketDO ticket = buildTicket(10L, 200L);
        when(adminUserApi.getUser(200L)).thenReturn(new AdminUserRespDTO().setId(200L).setDeptId(300L));
        when(deptApi.getDept(300L)).thenReturn(new DeptRespDTO().setId(300L).setLeaderUserId(null));

        // 调用
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言
        verify(notifySendService, times(1)).sendSingleNotifyToAdmin(eq(200L), eq("itsm_sla_overdue"), anyMap());
    }

    @Test
    public void testNotify_assigneeNotFound_onlyReporterFallbackIsNotUsed() {
        // 场景：已分派但查不到处理人（脏数据）→ 只跳过部门负责人，仍通知 assigneeId 本身
        TicketDO ticket = buildTicket(10L, 200L);
        when(adminUserApi.getUser(200L)).thenReturn(null);

        // 调用
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言：只通知 200，不查部门，也不退回通知提交人
        verify(notifySendService, times(1)).sendSingleNotifyToAdmin(eq(200L), eq("itsm_sla_overdue"), anyMap());
        verify(deptApi, never()).getDept(any());
    }

    @Test
    public void testNotify_sendFailed_loggedAndOthersStillNotified() {
        // 场景：给第一个人发送抛异常（模板缺失）→ 不影响第二个人
        TicketDO ticket = buildTicket(10L, 200L);
        when(adminUserApi.getUser(200L)).thenReturn(new AdminUserRespDTO().setId(200L).setDeptId(300L));
        when(deptApi.getDept(300L)).thenReturn(new DeptRespDTO().setId(300L).setLeaderUserId(400L));
        when(notifySendService.sendSingleNotifyToAdmin(eq(200L), anyString(), anyMap()))
                .thenThrow(new RuntimeException("NOTIFY_TEMPLATE_NOT_EXISTS"));

        // 调用（不抛异常）
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言：400 仍被通知
        verify(notifySendService).sendSingleNotifyToAdmin(eq(400L), eq("itsm_sla_overdue"), anyMap());
    }

    @Test
    public void testNotify_apiExceptions_degradedToDirectAssignee() {
        // 场景：AdminUserApi / DeptApi 抛异常（例如远程调用失败）→ 仍通知处理人本人
        TicketDO ticket = buildTicket(10L, 200L);
        when(adminUserApi.getUser(200L)).thenThrow(new RuntimeException("rpc error"));

        // 调用
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.WARNING);

        // 断言
        verify(notifySendService, times(1)).sendSingleNotifyToAdmin(eq(200L), eq("itsm_sla_warning"), anyMap());
    }

    @Test
    public void testNotify_noRecipient() {
        // 场景：既没有处理人也没有提交人 → 不发送任何通知
        TicketDO ticket = new TicketDO().setId(12L).setTicketNo("T202612260012").setTitle("脏数据")
                .setPriority(4).setReporterId(null).setReporterDeptId(null).setAssigneeId(null).setSlaDueTime(DUE_TIME);
        slaNotifier.notify(ticket, SlaNotifyLevelEnum.OVERDUE);
        verify(notifySendService, never()).sendSingleNotifyToAdmin(any(), anyString(), anyMap());
    }

    private static TicketDO buildTicket(Long id, Long assigneeId) {
        return new TicketDO().setId(id).setTicketNo("T202612260001").setTitle("登录失败")
                .setPriority(4).setReporterId(1L).setReporterDeptId(100L).setAssigneeId(assigneeId)
                .setSlaDueTime(DUE_TIME);
    }

}
