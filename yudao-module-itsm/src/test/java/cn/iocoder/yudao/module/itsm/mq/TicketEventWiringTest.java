package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateService;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.notify.TicketNotifyService;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchIndexService;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketFlowService;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketServiceImpl;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 事件接线测试（local 模式端到端，设计文档 §6.6）
 *
 * 装配真实链路：{@link TicketServiceImpl} → {@link LocalTicketEventPublisher}（Spring 事件）
 * → {@link TicketEventListener}（@EventListener）→ {@link TicketEventProcessor}
 * → {@link TicketNotifyService} / {@link TicketSearchIndexService}。
 *
 * 验证「创建 / 接单」这两个不需要 Flowable 任务的动作能真实走到监听器：
 * <ul>
 *     <li>创建工单 → 发布 TICKET_CREATED → 处理器写 ES 索引（elasticsearch 模式下存在的 Bean）、不发通知；</li>
 *     <li>接单（1 → 2）→ 发布 TICKET_UPDATED → 写索引、不发通知；</li>
 *     <li>事务未提交时事件不发出（publishAfterCommit）；提交后监听器按 ticketId 重新读库拿到最新状态。</li>
 * </ul>
 *
 * 分派 / 退回事件（TICKET_ASSIGNED / TICKET_REJECTED）的发布由 {@code TicketTaskFlowTest} 的真实 Flowable
 * 流程覆盖，通知内容由 {@code TicketNotifyServiceTest} 覆盖。
 */
@Import({TicketServiceImpl.class, LocalTicketEventPublisher.class, TicketEventListener.class,
        TicketEventProcessor.class})
public class TicketEventWiringTest extends BaseDbUnitTest {

    @Resource
    private TicketServiceImpl ticketService;

    @Resource
    private TicketMapper ticketMapper;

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
     * 模拟 elasticsearch 模式下装配的索引同步 Bean（db 模式下不存在，见 TicketEventProcessor 的短路分支）
     */
    @MockitoBean
    private TicketSearchIndexService ticketSearchIndexService;
    @MockitoBean
    private TicketNotifyService ticketNotifyService;

    @Test
    public void testCreateTicket_publishesCreatedEvent_indexUpsertNotNotify() {
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-event-1");

        // 调用：创建工单 → 事务提交后发布 TICKET_CREATED → local 监听器同步执行
        Long ticketId = ticketService.createTicket(1L, 100L, buildCreateReqVO());

        // 断言：监听器重新读库拿到工单，索引 upsert 了最新数据；创建不是通知事件
        org.mockito.ArgumentCaptor<TicketDO> captor = org.mockito.ArgumentCaptor.forClass(TicketDO.class);
        verify(ticketSearchIndexService).upsert(captor.capture());
        assertEquals(ticketId, captor.getValue().getId());
        assertEquals("process-instance-event-1", captor.getValue().getProcessInstanceId());
        verify(ticketNotifyService, never()).notifyTicketAssigned(any());
        verify(ticketNotifyService, never()).notifyTicketRejected(any(), any());
    }

    @Test
    public void testAcceptTicket_publishesUpdatedEvent_indexUpsertLatestStatus() {
        // mock 数据：已分派工单（直接写库）
        TicketDO ticket = new TicketDO().setTicketNo("T202612260901").setTitle("登录失败")
                .setContent("无法登录").setStatus(TicketStatusEnum.ASSIGNED.getStatus())
                .setPriority(TicketPriorityEnum.HIGH.getPriority()).setReporterId(1L)
                .setReporterDeptId(100L).setAssigneeId(200L).setSlaStatus(0);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);

        // 调用：接单 1 → 2 → 发布 TICKET_UPDATED
        ticketService.acceptTicket(ticket.getId(), 200L);

        // 断言：索引写入的是接单后的最新状态（2 处理中 + acceptedTime）
        org.mockito.ArgumentCaptor<TicketDO> captor = org.mockito.ArgumentCaptor.forClass(TicketDO.class);
        verify(ticketSearchIndexService).upsert(captor.capture());
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), captor.getValue().getStatus());
        assertNotNull(captor.getValue().getAcceptedTime());
        verify(ticketNotifyService, never()).notifyTicketAssigned(any());
    }

    @Test
    public void testCreateTicket_failed_rollback_listenerNotInvoked() {
        when(ticketFlowService.startFlow(any())).thenThrow(new RuntimeException("flow launch failed"));

        // 调用：流程启动失败 → 事务回滚 → publishAfterCommit 的回调不会执行
        try {
            ticketService.createTicket(1L, 100L, buildCreateReqVO());
            org.junit.jupiter.api.Assertions.fail("应抛出异常");
        } catch (RuntimeException expected) {
            // 忽略
        }

        // 断言：没有发出任何索引写入 / 通知（回滚的工单不能进搜索索引）
        verify(ticketSearchIndexService, never()).upsert(any());
        verify(ticketNotifyService, never()).notifyTicketAssigned(any());
    }

    @Test
    public void testCreateTicket_afterCommitListenerSeesCommittedTicket() {
        // 验证事件确实在事务提交后才触发：监听器（mock 的索引同步）被调用时工单已提交（新事务/无事务也能查到）
        when(ticketFlowService.startFlow(any())).thenReturn("pi-after-commit");

        Long ticketId = ticketService.createTicket(1L, 100L, buildCreateReqVO());

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(ticketSearchIndexService);
        org.mockito.ArgumentCaptor<TicketDO> captor = org.mockito.ArgumentCaptor.forClass(TicketDO.class);
        inOrder.verify(ticketSearchIndexService).upsert(captor.capture());
        assertEquals(ticketId, captor.getValue().getId());
        // 监听器拿到的工单来自重新读库（不是事件快照）：processInstanceId 已回写
        assertEquals("pi-after-commit", captor.getValue().getProcessInstanceId());
        // 事务提交后数据库里工单存在（createTicket 返回值即持久化 id）
        assertNotNull(ticketMapper.selectById(ticketId));
    }

    private static TicketCreateReqVO buildCreateReqVO() {
        return new TicketCreateReqVO().setTitle("登录失败").setContent("无法登录系统")
                .setCategoryId(10L).setPriority(TicketPriorityEnum.HIGH.getPriority());
    }

}
