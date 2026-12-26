package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import com.baomidou.lock.annotation.Lock4j;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SlaNotifyDispatcher} 的单元测试类
 *
 * 覆盖设计文档 §6.4 的「防重通知」：@Lock4j 注解 + Redis 已通知标记 + 异常降级。
 */
public class SlaNotifyDispatcherTest extends BaseMockitoUnitTest {

    @InjectMocks
    private SlaNotifyDispatcher dispatcher;

    @Mock
    private SlaNotifiedMarker slaNotifiedMarker;
    @Mock
    private SlaNotifier slaNotifier;

    @Test
    public void testDispatch_lock4jAnnotation() throws NoSuchMethodException {
        // 断言：通知方法上有基座 @Lock4j（不是自研锁），锁 key 表达式包含工单编号 + 通知级别
        Method method = SlaNotifyDispatcher.class.getMethod("dispatch", TicketDO.class, SlaNotifyLevelEnum.class);
        Lock4j lock4j = method.getAnnotation(Lock4j.class);
        assertNotNull(lock4j);
        assertEquals(1, lock4j.keys().length);
        assertEquals("#ticket.id + ':' + #level.getLevel()", lock4j.keys()[0]);
        assertEquals(SlaNotifyDispatcher.NOTIFY_LOCK_EXPIRE_MILLIS, lock4j.expire());
        assertEquals(0, lock4j.acquireTimeout());
    }

    @Test
    public void testDispatch_lockKeyDiffersByLevel() throws NoSuchMethodException {
        // 场景：同一张工单的 warning 与 overdue 是两次独立通知，锁 key 必须不同，否则会互相争抢导致某次被丢弃
        Method method = SlaNotifyDispatcher.class.getMethod("dispatch", TicketDO.class, SlaNotifyLevelEnum.class);
        Lock4j lock4j = method.getAnnotation(Lock4j.class);
        TicketDO ticket = buildTicket(10L);

        // 用与 lock4j DefaultLockKeyBuilder 相同的方式（SpEL + 参数名发现）求值锁 key
        String warningKey = evaluateLockKey(lock4j.keys()[0], method, ticket, SlaNotifyLevelEnum.WARNING);
        String overdueKey = evaluateLockKey(lock4j.keys()[0], method, ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言：key 形如 {ticketId}:{level}，两个级别得到不同的 key
        assertEquals("10:warning", warningKey);
        assertEquals("10:overdue", overdueKey);
        assertNotEquals(warningKey, overdueKey);
    }

    @Test
    public void testDispatch_sameTicket_bothLevelsNotified() {
        // 场景：同一张工单先预警、再升级为超时 → 两次通知各自独立成功（标记 key 不同、锁 key 不同）
        TicketDO ticket = buildTicket(10L);
        when(slaNotifiedMarker.markIfAbsent(10L, SlaNotifyLevelEnum.WARNING)).thenReturn(true);
        when(slaNotifiedMarker.markIfAbsent(10L, SlaNotifyLevelEnum.OVERDUE)).thenReturn(true);

        // 调用：先 warning 再 overdue
        dispatcher.dispatch(ticket, SlaNotifyLevelEnum.WARNING);
        dispatcher.dispatch(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言：两次都通知了
        verify(slaNotifier).notify(ticket, SlaNotifyLevelEnum.WARNING);
        verify(slaNotifier).notify(ticket, SlaNotifyLevelEnum.OVERDUE);
        verify(slaNotifier, times(2)).notify(any(TicketDO.class), any(SlaNotifyLevelEnum.class));
    }

    /**
     * 按 lock4j {@code DefaultLockKeyBuilder#getSpelDefinitionKey} 的求值方式计算 SpEL 锁 key：
     * {@code MethodBasedEvaluationContext(目标对象, 方法, 实参, DefaultParameterNameDiscoverer)}，
     * 参数名来自 {@code -parameters} 编译参数，表达式里用 {@code #参数名} 引用实参。
     */
    private static String evaluateLockKey(String spel, Method method, Object... args) {
        // 直接复用 Spring 的 MethodBasedEvaluationContext：与 lock4j 内部一致
        var evaluationContext = new org.springframework.context.expression.MethodBasedEvaluationContext(
                new SlaNotifyDispatcher(), method, args,
                new org.springframework.core.DefaultParameterNameDiscoverer());
        return new org.springframework.expression.spel.standard.SpelExpressionParser()
                .parseExpression(spel).getValue(evaluationContext, String.class);
    }

    @Test
    public void testDispatch_firstTime_notified() {
        // mock 数据：已通知标记写入成功
        TicketDO ticket = buildTicket(10L);
        when(slaNotifiedMarker.markIfAbsent(10L, SlaNotifyLevelEnum.OVERDUE)).thenReturn(true);

        // 调用
        dispatcher.dispatch(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言
        verify(slaNotifier).notify(ticket, SlaNotifyLevelEnum.OVERDUE);
    }

    @Test
    public void testDispatch_alreadyNotified_skipped() {
        // mock 数据：标记已存在（之前通知过）
        TicketDO ticket = buildTicket(10L);
        when(slaNotifiedMarker.markIfAbsent(10L, SlaNotifyLevelEnum.OVERDUE)).thenReturn(false);

        // 调用
        dispatcher.dispatch(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言：不重复通知
        verify(slaNotifier, never()).notify(any(), any());
    }

    @Test
    public void testDispatch_markerFailure_degradedToNotify() {
        // 场景：Redis 不可用（标记写入抛异常）→ 降级为「数据库 CAS 防重」继续通知，不丢通知
        TicketDO ticket = buildTicket(10L);
        when(slaNotifiedMarker.markIfAbsent(10L, SlaNotifyLevelEnum.WARNING))
                .thenThrow(new RuntimeException("redis down"));

        // 调用
        dispatcher.dispatch(ticket, SlaNotifyLevelEnum.WARNING);

        // 断言：仍发送通知
        verify(slaNotifier).notify(ticket, SlaNotifyLevelEnum.WARNING);
    }

    @Test
    public void testDispatch_notifierThrows_swallowed() {
        // 场景：站内信发送失败 → 异常被吞掉只记日志，不影响扫描循环
        TicketDO ticket = buildTicket(10L);
        when(slaNotifiedMarker.markIfAbsent(10L, SlaNotifyLevelEnum.OVERDUE)).thenReturn(true);
        doThrow(new RuntimeException("notify template not exists"))
                .when(slaNotifier).notify(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 调用（不抛异常）
        dispatcher.dispatch(ticket, SlaNotifyLevelEnum.OVERDUE);

        // 断言
        verify(slaNotifier).notify(ticket, SlaNotifyLevelEnum.OVERDUE);
    }

    private static TicketDO buildTicket(Long id) {
        return new TicketDO().setId(id).setTicketNo("T202612260001").setTitle("登录失败").setPriority(4);
    }

}
