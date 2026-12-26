package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateService;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.mq.TicketEvent;
import cn.iocoder.yudao.module.itsm.mq.TicketEventPublisher;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketServiceImpl} 事件发布接线的单元测试类（设计文档 §6.6）
 *
 * 验证「分派 / 验收驳回 / 处理人退回」三个动作分别发布正确的事件类型与退回原因：
 * - 分派 → {@link TicketEventTypeEnum#TICKET_ASSIGNED}（通知处理人）；
 * - 验收驳回 → {@link TicketEventTypeEnum#TICKET_REJECTED} + reason（通知处理人）；
 * - 处理人退回 → {@link TicketEventTypeEnum#TICKET_REJECTED} + reason（assignee 清空后通知提交人）。
 *
 * 真实 Flowable 链路由 {@code TicketTaskFlowTest} 覆盖，这里只 mock 流程服务，聚焦「发了什么事件」。
 */
public class TicketEventPublishTest extends BaseMockitoUnitTest {

    @Mock
    private TicketMapper ticketMapper;
    @Mock
    private TicketFlowService ticketFlowService;
    @Mock
    private BpmTaskQueryService bpmTaskQueryService;
    @Mock
    private BpmTaskUpdateService bpmTaskUpdateService;
    @Mock
    private BpmProcessInstanceUpdateService bpmProcessInstanceUpdateService;
    @Mock
    private AdminUserApi adminUserApi;
    @Mock
    private SlaService slaService;

    private TicketServiceImpl ticketService;
    private final List<TicketEvent> publishedEvents = new ArrayList<>();

    @BeforeEach
    public void setUp() {
        ticketService = new TicketServiceImpl();
        ReflectionTestUtils.setField(ticketService, "ticketMapper", ticketMapper);
        ReflectionTestUtils.setField(ticketService, "ticketFlowService", ticketFlowService);
        ReflectionTestUtils.setField(ticketService, "bpmTaskQueryService", bpmTaskQueryService);
        ReflectionTestUtils.setField(ticketService, "bpmTaskUpdateService", bpmTaskUpdateService);
        ReflectionTestUtils.setField(ticketService, "bpmProcessInstanceUpdateService", bpmProcessInstanceUpdateService);
        ReflectionTestUtils.setField(ticketService, "adminUserApi", adminUserApi);
        ReflectionTestUtils.setField(ticketService, "slaService", slaService);

        TicketEventPublisher recordingPublisher = publishedEvents::add;
        @SuppressWarnings("unchecked")
        ObjectProvider<TicketEventPublisher> provider = mock(ObjectProvider.class);
        org.mockito.Mockito.lenient().when(provider.getIfAvailable()).thenReturn(recordingPublisher);
        ReflectionTestUtils.setField(ticketService, "ticketEventPublisherProvider", provider);
    }

    @Test
    public void testAssignTicket_publishesAssignedEvent() {
        mockTicket(10L, TicketFlowService.TASK_DEFINE_KEY_ASSIGN);
        when(adminUserApi.getUser(200L)).thenReturn(new AdminUserRespDTO().setId(200L)
                .setStatus(CommonStatusEnum.ENABLE.getStatus()));

        ticketService.assignTicket(10L, 200L, 1L);

        assertEquals(1, publishedEvents.size());
        TicketEvent event = publishedEvents.get(0);
        assertEquals(TicketEventTypeEnum.TICKET_ASSIGNED, event.getType());
        assertEquals(10L, event.getTicketId());
        verify(ticketMapper).assign(10L, 200L);
        verify(bpmTaskUpdateService).approveTask(any(), any());
    }

    @Test
    public void testRejectAcceptance_publishesRejectedEventWithReason() {
        mockTicket(10L, TicketFlowService.TASK_DEFINE_KEY_ACCEPT);

        ticketService.rejectAcceptance(10L, 1L, "问题未解决");

        assertEquals(1, publishedEvents.size());
        TicketEvent event = publishedEvents.get(0);
        assertEquals(TicketEventTypeEnum.TICKET_REJECTED, event.getType());
        assertEquals(10L, event.getTicketId());
        assertEquals("问题未解决", event.getReason());
        verify(ticketMapper).clearResolvedTime(10L);
        verify(bpmTaskUpdateService).rejectTask(any(), any());
    }

    @Test
    public void testRejectAssignment_publishesRejectedEventAndClearsAssignee() {
        mockTicket(10L, TicketFlowService.TASK_DEFINE_KEY_HANDLE);

        ticketService.rejectAssignment(10L, 200L, "不是我的问题");

        assertEquals(1, publishedEvents.size());
        TicketEvent event = publishedEvents.get(0);
        assertEquals(TicketEventTypeEnum.TICKET_REJECTED, event.getType());
        assertEquals(10L, event.getTicketId());
        assertEquals("不是我的问题", event.getReason());
        verify(ticketMapper).clearAssignee(10L);
        verify(bpmTaskUpdateService).rejectTask(any(), any());
    }

    @Test
    public void testAssignTicket_failValidation_publishesNothing() {
        // 工单不存在 → 抛 TICKET_NOT_EXISTS，不发布事件
        when(ticketMapper.selectById(99L)).thenReturn(null);
        try {
            ticketService.assignTicket(99L, 200L, 1L);
        } catch (RuntimeException expected) {
            // expected
        }
        assertEquals(0, publishedEvents.size());
    }

    private void mockTicket(Long ticketId, String taskDefineKey) {
        TicketDO ticket = new TicketDO().setId(ticketId).setTicketNo("T202612260001").setTitle("登录失败")
                .setStatus(1).setPriority(4).setReporterId(1L).setReporterDeptId(100L)
                .setProcessInstanceId("pi-1").setAssigneeId(200L);
        ticket.setTenantId(1L);
        when(ticketMapper.selectById(ticketId)).thenReturn(ticket);
        Task task = mock(Task.class);
        when(task.getId()).thenReturn("task-" + taskDefineKey);
        when(bpmTaskQueryService.getRunningTaskListByProcessInstanceId(anyString(), any(), anyString()))
                .thenReturn(List.of(task));
    }

}
