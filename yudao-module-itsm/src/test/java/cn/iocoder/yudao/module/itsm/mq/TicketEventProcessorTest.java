package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.service.notify.TicketNotifyService;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchIndexService;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketEventProcessor}（以及 {@link TicketEventListener}）的单元测试类
 *
 * 覆盖：分派 → 通知处理人 + 写索引；退回 → 通知对应的人 + 写索引；
 * 创建 / 更新 → 只写索引；删除 → 只删索引；db 模式（无索引 Bean）→ 不读库；
 * 通知 / 索引抛异常不影响另一侧。
 *
 * {@link TicketEventProcessor} 的字段用 {@code @Resource} 注入，Mockito 的 {@code @InjectMocks}
 * 也能按类型注入 ObjectProvider，这里用反射设置更直观。
 */
public class TicketEventProcessorTest extends BaseMockitoUnitTest {

    @Mock
    private TicketMapper ticketMapper;
    @Mock
    private TicketNotifyService ticketNotifyService;
    @Mock
    private TicketSearchIndexService ticketSearchIndexService;
    @Mock
    private ObjectProvider<TicketSearchIndexService> indexServiceProvider;

    private TicketEventProcessor newProcessor(boolean esMode) {
        TicketEventProcessor processor = new TicketEventProcessor();
        org.springframework.test.util.ReflectionTestUtils.setField(processor, "ticketMapper", ticketMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(processor, "ticketNotifyService", ticketNotifyService);
        if (esMode) {
            org.mockito.Mockito.lenient().when(indexServiceProvider.getIfAvailable()).thenReturn(ticketSearchIndexService);
        } else {
            org.mockito.Mockito.lenient().when(indexServiceProvider.getIfAvailable()).thenReturn(null);
        }
        org.springframework.test.util.ReflectionTestUtils.setField(processor, "ticketSearchIndexServiceProvider",
                indexServiceProvider);
        return processor;
    }

    @Test
    public void testProcess_assigned_esMode_notifyAndUpsert() {
        TicketDO ticket = new TicketDO().setId(10L).setAssigneeId(200L).setTitle("登录失败");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        newProcessor(true).process(event);

        verify(ticketNotifyService).notifyTicketAssigned(ticket);
        verify(ticketSearchIndexService).upsert(ticket);
    }

    @Test
    public void testProcess_assigned_dbMode_notifyOnly_noUpsert() {
        TicketDO ticket = new TicketDO().setId(10L).setAssigneeId(200L);
        when(ticketMapper.selectById(10L)).thenReturn(ticket);

        newProcessor(false).process(TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L));

        verify(ticketNotifyService).notifyTicketAssigned(ticket);
        verify(ticketSearchIndexService, never()).upsert(any());
    }

    @Test
    public void testProcess_rejected_notifyWithReason() {
        TicketDO ticket = new TicketDO().setId(10L).setReporterId(1L);
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_REJECTED, 10L, 1L);
        event.setReason("不是我的问题");

        newProcessor(true).process(event);

        verify(ticketNotifyService).notifyTicketRejected(ticket, "不是我的问题");
        verify(ticketSearchIndexService).upsert(ticket);
    }

    @Test
    public void testProcess_updated_upsertOnly_noNotify() {
        TicketDO ticket = new TicketDO().setId(10L);
        when(ticketMapper.selectById(10L)).thenReturn(ticket);

        newProcessor(true).process(TicketEvent.of(TicketEventTypeEnum.TICKET_UPDATED, 10L, 1L));

        verify(ticketSearchIndexService).upsert(ticket);
        verify(ticketNotifyService, never()).notifyTicketAssigned(any());
        verify(ticketNotifyService, never()).notifyTicketRejected(any(), anyString());
    }

    @Test
    public void testProcess_created_dbMode_shortCircuitsWithoutQuery() {
        // db 模式 + 无通知的事件类型 → 不用读库
        newProcessor(false).process(TicketEvent.of(TicketEventTypeEnum.TICKET_CREATED, 10L, 1L));
        verify(ticketMapper, never()).selectById(any());
    }

    @Test
    public void testProcess_deleted_esMode_deleteOnly_noQuery() {
        newProcessor(true).process(TicketEvent.of(TicketEventTypeEnum.TICKET_DELETED, 10L, 1L));
        verify(ticketSearchIndexService).delete(10L);
        verify(ticketMapper, never()).selectById(any());
    }

    @Test
    public void testProcess_ticketGone_deletesStaleIndex() {
        when(ticketMapper.selectById(10L)).thenReturn(null);
        newProcessor(true).process(TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L));
        verify(ticketSearchIndexService).delete(10L);
        verify(ticketNotifyService, never()).notifyTicketAssigned(any());
    }

    @Test
    public void testProcess_indexThrows_notifyStillDone() {
        TicketDO ticket = new TicketDO().setId(10L).setAssigneeId(200L);
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        doThrow(new RuntimeException("es down")).when(ticketSearchIndexService).upsert(ticket);

        // 不抛异常（索引失败只记日志，不能影响通知与 MQ ack）
        newProcessor(true).process(TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L));

        verify(ticketNotifyService).notifyTicketAssigned(ticket);
    }

    @Test
    public void testProcess_notifyThrows_exceptionPropagates_indexNotDone() {
        // 真实 TicketNotifyServiceImpl 自己吞异常；mock 直接抛时处理器不兜底通知异常（交由消费入口记录并重投），
        // 这是有意为之：通知异常若被 Processor 吞掉，MQ 会 ack 导致丢通知
        TicketDO ticket = new TicketDO().setId(10L).setAssigneeId(200L);
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        doThrow(new RuntimeException("notify boom")).when(ticketNotifyService).notifyTicketAssigned(ticket);

        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () ->
                newProcessor(true).process(TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L)));
        verify(ticketSearchIndexService, never()).upsert(any());
    }

    @Test
    public void testProcess_missingTenantId_noContext_explicitIgnore() {
        // 事件与线程都没有租户（如测试切片 / 历史消息）：不能静默处理，但也不能丢事件——
        // 记 warn 后显式 executeIgnore 处理
        TicketDO ticket = new TicketDO().setId(10L).setAssigneeId(200L);
        java.util.concurrent.atomic.AtomicReference<Boolean> ignoredDuringQuery =
                new java.util.concurrent.atomic.AtomicReference<>();
        when(ticketMapper.selectById(10L)).thenAnswer(invocation -> {
            ignoredDuringQuery.set(TenantContextHolder.isIgnore());
            return ticket;
        });
        try {
            newProcessor(true).process(new TicketEvent().setType(TicketEventTypeEnum.TICKET_ASSIGNED)
                    .setTicketId(10L).setTenantId(null));
        } finally {
            TenantContextHolder.clear();
        }
        // 断言：在显式忽略租户的上下文下处理（不是无上下文裸跑）
        assertEquals(Boolean.TRUE, ignoredDuringQuery.get());
        verify(ticketNotifyService).notifyTicketAssigned(ticket);
        verify(ticketSearchIndexService).upsert(ticket);
    }

    @Test
    public void testProcess_missingTenantId_usesThreadTenantContext() {
        // 事件缺租户但当前线程有租户上下文（MQ 拦截器已恢复 / local 发布线程）：按线程租户处理
        TicketDO ticket = new TicketDO().setId(10L).setAssigneeId(200L);
        java.util.concurrent.atomic.AtomicReference<Long> tenantDuringQuery = new java.util.concurrent.atomic.AtomicReference<>();
        when(ticketMapper.selectById(10L)).thenAnswer(invocation -> {
            tenantDuringQuery.set(TenantContextHolder.getTenantId());
            return ticket;
        });
        TenantContextHolder.setTenantId(2L);
        try {
            newProcessor(false).process(new TicketEvent().setType(TicketEventTypeEnum.TICKET_ASSIGNED)
                    .setTicketId(10L));
        } finally {
            TenantContextHolder.clear();
        }
        assertEquals(2L, tenantDuringQuery.get());
        verify(ticketNotifyService).notifyTicketAssigned(ticket);
    }

    @Test
    public void testProcess_incompleteEventIgnored() {
        newProcessor(true).process(null);
        newProcessor(true).process(new TicketEvent());
        verify(ticketMapper, never()).selectById(any());
        verify(ticketSearchIndexService, never()).upsert(any());
    }

    // ========== TicketEventListener（local 入口） ==========

    @Test
    public void testLocalListener_delegatesToProcessor() {
        TicketEventProcessor processor = Mockito.mock(TicketEventProcessor.class);
        TicketEventListener listener = new TicketEventListener(processor);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        listener.onTicketEvent(event);

        verify(processor).process(event);
    }

    @Test
    public void testLocalListener_exceptionSwallowed() {
        TicketEventProcessor processor = Mockito.mock(TicketEventProcessor.class);
        doThrow(new RuntimeException("boom")).when(processor).process(any());
        // 不抛异常：本地监听器异常不能反向让发布方（业务事务）失败
        new TicketEventListener(processor).onTicketEvent(TicketEvent.of(TicketEventTypeEnum.TICKET_UPDATED, 10L, 1L));
        verify(processor).process(any());
    }

    @Test
    public void testRedisPublisher_implementsPublisher() {
        // 编译期契约：三种发布器都实现 TicketEventPublisher
        assert TicketEventPublisher.class.isAssignableFrom(LocalTicketEventPublisher.class);
        assert TicketEventPublisher.class.isAssignableFrom(RedisTicketEventPublisher.class);
        assert TicketEventPublisher.class.isAssignableFrom(RabbitTicketEventPublisher.class);
    }

}
