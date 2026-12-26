package cn.iocoder.yudao.module.itsm.framework.flowable;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.mq.TicketEvent;
import cn.iocoder.yudao.module.itsm.mq.TicketEventPublisher;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketFlowService;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.impl.event.FlowableEntityEventImpl;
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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketFlowListener} 的状态投影 → 工单事件发布 的单元测试类
 *
 * 为什么单独测：Flowable 驱动的状态变化（分派 / 待验收 / 驳回回到处理中 / 关闭）不经过
 * TicketServiceImpl，若不发事件，elasticsearch 模式的索引就永远停在旧状态。
 * 这里 mock Mapper 与发布器，只验证「投影成功后发了 TICKET_UPDATED」与「没投影成功时不发」。
 */
public class TicketFlowListenerEventPublishTest extends BaseMockitoUnitTest {

    @Mock
    private TicketMapper ticketMapper;

    private TicketFlowListener listener;
    private final List<TicketEvent> published = new ArrayList<>();

    @Mock
    private cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService ticketCacheService;

    @BeforeEach
    public void setUp() {
        listener = new TicketFlowListener();
        ReflectionTestUtils.setField(listener, "ticketMapper", ticketMapper);
        TicketEventPublisher publisher = published::add;
        @SuppressWarnings("unchecked")
        ObjectProvider<TicketEventPublisher> provider = mock(ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(publisher);
        ReflectionTestUtils.setField(listener, "ticketEventPublisherProvider", provider);
        @SuppressWarnings("unchecked")
        ObjectProvider<cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService> cacheProvider =
                mock(ObjectProvider.class);
        lenient().when(cacheProvider.getIfAvailable()).thenReturn(ticketCacheService);
        ReflectionTestUtils.setField(listener, "ticketCacheServiceProvider", cacheProvider);
    }

    @Test
    public void testProjection_publishesUpdatedEvent() {
        TicketDO ticket = buildTicket(TicketStatusEnum.NEW);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);
        when(ticketMapper.updateStatusIfNotEqual(10L, TicketStatusEnum.ASSIGNED.getStatus())).thenReturn(1);

        listener.onEvent(buildTaskCreatedEvent("pi-1", TicketFlowService.TASK_DEFINE_KEY_ASSIGN));

        assertEquals(1, published.size());
        assertEquals(TicketEventTypeEnum.TICKET_UPDATED, published.get(0).getType());
        assertEquals(10L, published.get(0).getTicketId());
        verify(ticketMapper).updateStatusIfNotEqual(10L, TicketStatusEnum.ASSIGNED.getStatus());
    }

    @Test
    public void testProjection_noChange_noEvent() {
        // 重复事件：条件更新影响 0 行 → 不重复发事件（避免 MQ 无意义消息）
        TicketDO ticket = buildTicket(TicketStatusEnum.ASSIGNED);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);
        when(ticketMapper.updateStatusIfNotEqual(10L, TicketStatusEnum.ASSIGNED.getStatus())).thenReturn(0);

        listener.onEvent(buildTaskCreatedEvent("pi-1", TicketFlowService.TASK_DEFINE_KEY_ASSIGN));

        assertEquals(0, published.size());
    }

    @Test
    public void testProjection_closedTicket_ignored() {
        // 已关闭是终态：迟到的 TASK_CREATED 不投影、不发事件
        TicketDO ticket = buildTicket(TicketStatusEnum.CLOSED);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);

        listener.onEvent(buildTaskCreatedEvent("pi-1", TicketFlowService.TASK_DEFINE_KEY_ACCEPT));

        assertEquals(0, published.size());
        verify(ticketMapper, org.mockito.Mockito.never()).updateStatusIfNotEqual(anyLong(), anyInt());
    }

    @Test
    public void testPublishFailure_doesNotThrow() {
        // 发布器抛异常：投影已完成，监听器不能把异常抛给 Flowable（isFailOnException=false 的配套保证）
        TicketDO ticket = buildTicket(TicketStatusEnum.NEW);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);
        when(ticketMapper.updateStatusIfNotEqual(10L, TicketStatusEnum.ASSIGNED.getStatus())).thenReturn(1);
        TicketEventPublisher brokenPublisher = event -> {
            throw new RuntimeException("mq down");
        };
        @SuppressWarnings("unchecked")
        ObjectProvider<TicketEventPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(brokenPublisher);
        ReflectionTestUtils.setField(listener, "ticketEventPublisherProvider", provider);

        listener.onEvent(buildTaskCreatedEvent("pi-1", TicketFlowService.TASK_DEFINE_KEY_ASSIGN));

        verify(ticketMapper).updateStatusIfNotEqual(eq(10L), eq(TicketStatusEnum.ASSIGNED.getStatus()));
    }

    // ========== 写时失效（设计文档 §6.8.1） ==========

    @Test
    public void testProjection_evictsTicketCache() {
        // 投影成功 → 删除工单详情缓存
        TicketDO ticket = buildTicket(TicketStatusEnum.NEW);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);
        when(ticketMapper.updateStatusIfNotEqual(10L, TicketStatusEnum.ASSIGNED.getStatus())).thenReturn(1);

        listener.onEvent(buildTaskCreatedEvent("pi-1", TicketFlowService.TASK_DEFINE_KEY_ASSIGN));

        verify(ticketCacheService).evict(10L);
    }

    @Test
    public void testProjection_noChange_noEvict() {
        // 重复事件（条件更新影响 0 行）→ 不 evict
        TicketDO ticket = buildTicket(TicketStatusEnum.ASSIGNED);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);
        when(ticketMapper.updateStatusIfNotEqual(10L, TicketStatusEnum.ASSIGNED.getStatus())).thenReturn(0);

        listener.onEvent(buildTaskCreatedEvent("pi-1", TicketFlowService.TASK_DEFINE_KEY_ASSIGN));

        verify(ticketCacheService, org.mockito.Mockito.never()).evict(anyLong());
    }

    @Test
    public void testProcessInstanceApprove_closedTicket_evictsCache() {
        // 流程结束（验收通过）→ 监听器把工单置为 4 已关闭 → 删除详情缓存
        TicketDO ticket = buildTicket(TicketStatusEnum.PENDING_ACCEPT);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);
        when(ticketMapper.close(eq(10L), any())).thenReturn(1);

        listener.onApplicationEvent(buildProcessInstanceEvent("pi-1",
                cn.iocoder.yudao.module.bpm.enums.task.BpmProcessInstanceStatusEnum.APPROVE.getStatus()));

        verify(ticketCacheService).evict(10L);
    }

    @Test
    public void testProcessInstanceApprove_closedTicket_evictsOnlyWhenClosed() {
        // 重复事件（close 影响 0 行）→ 不 evict
        TicketDO ticket = buildTicket(TicketStatusEnum.CLOSED);
        when(ticketMapper.selectByProcessInstanceId("pi-1")).thenReturn(ticket);
        when(ticketMapper.close(eq(10L), any())).thenReturn(0);

        listener.onApplicationEvent(buildProcessInstanceEvent("pi-1",
                cn.iocoder.yudao.module.bpm.enums.task.BpmProcessInstanceStatusEnum.APPROVE.getStatus()));

        verify(ticketCacheService, org.mockito.Mockito.never()).evict(anyLong());
    }

    private static cn.iocoder.yudao.module.bpm.api.event.BpmProcessInstanceStatusEvent buildProcessInstanceEvent(
            String processInstanceId, Integer status) {
        cn.iocoder.yudao.module.bpm.api.event.BpmProcessInstanceStatusEvent event =
                new cn.iocoder.yudao.module.bpm.api.event.BpmProcessInstanceStatusEvent("test");
        event.setId(processInstanceId);
        event.setProcessDefinitionKey(TicketFlowService.PROCESS_DEFINITION_KEY);
        event.setStatus(status);
        return event;
    }

    private static TicketDO buildTicket(TicketStatusEnum status) {
        TicketDO ticket = new TicketDO().setId(10L).setTicketNo("T202612260001").setTitle("登录失败")
                .setStatus(status.getStatus()).setPriority(4).setReporterId(1L).setReporterDeptId(100L);
        ticket.setTenantId(1L);
        return ticket;
    }

    private static FlowableEntityEventImpl buildTaskCreatedEvent(String processInstanceId, String taskDefinitionKey) {
        Task task = mock(Task.class);
        when(task.getTaskDefinitionKey()).thenReturn(taskDefinitionKey);
        when(task.getProcessInstanceId()).thenReturn(processInstanceId);
        when(task.getTenantId()).thenReturn("1");
        FlowableEntityEventImpl event = new FlowableEntityEventImpl(task, FlowableEngineEventType.TASK_CREATED);
        event.setProcessInstanceId(processInstanceId);
        return event;
    }

}
