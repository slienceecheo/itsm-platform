package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import com.baomidou.lock.annotation.Lock4j;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.Spy;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketCacheService} 的单元测试类（设计文档 §6.8.1）
 *
 * 装配说明：{@code BaseDbUnitTest} 切片没有 Redis、也没有 Lock4j AOP 代理，
 * 所以这里用 Mockito 单元测试 + 内存 {@link InMemoryTicketCacheStore} 验证缓存逻辑：
 * <ol>
 *     <li>miss → 查 DB → 回填（TTL 5min）；</li>
 *     <li>hit → 不查 DB；</li>
 *     <li>evict → 下一次读重新回源并拿到新值；</li>
 *     <li>穿透：不存在的 id 写空值标记（TTL 30s），下一次读不查 DB；</li>
 *     <li>击穿：double-check——拿到锁后先二次检查缓存，命中则不查 DB；</li>
 *     <li>@Lock4j 注解存在且锁 key 为 {@code itsm:ticket:lock:{id}}；</li>
 *     <li>缓存异常 / 损坏时不阻断业务（降级回源）。</li>
 * </ol>
 */
public class TicketCacheTest extends BaseMockitoUnitTest {

    @Mock
    private TicketMapper ticketMapper;

    @Spy
    private InMemoryTicketCacheStore cacheStore = new InMemoryTicketCacheStore();

    private TicketCacheService ticketCacheService;

    @BeforeEach
    public void setUp() {
        cacheStore.clear();
        ticketCacheService = new TicketCacheService();
        org.springframework.test.util.ReflectionTestUtils.setField(ticketCacheService, "ticketMapper", ticketMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(ticketCacheService, "ticketCacheStoreProvider",
                new org.springframework.beans.factory.support.StaticListableBeanFactory(
                        java.util.Map.of("ticketCacheStore", cacheStore))
                        .getBeanProvider(TicketCacheStore.class));
    }

    // ========== 1. miss → 回填；hit → 不查 DB ==========

    @Test
    public void testGet_cacheMiss_loadFromDbAndFill() {
        // mock 数据：库里有一张工单
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);

        // 调用：第一次读（miss）
        TicketDO result = ticketCacheService.loadThroughLock(10L);

        // 断言：返回 DB 数据，并回填缓存（TTL 5min）
        assertNotNull(result);
        assertEquals(10L, result.getId());
        assertEquals("T202612260001", result.getTicketNo());
        verify(ticketMapper, times(1)).selectById(10L);
        assertEquals(TicketCacheService.TICKET_CACHE_TTL_SECONDS, cacheStore.ttlOf(10L));
        assertNotNull(cacheStore.rawValue(10L));
    }

    @Test
    public void testGet_cacheHit_noDbQuery() {
        // mock 数据：缓存里已有工单（上一次读回填的）
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        ticketCacheService.loadThroughLock(10L);
        // 清掉 mock 调用记录，准备第二轮
        org.mockito.Mockito.clearInvocations(ticketMapper);

        // 调用：第二次读（hit）
        TicketDO result = ticketCacheService.loadThroughLock(10L);

        // 断言：直接命中缓存，不再查 DB
        assertNotNull(result);
        assertEquals(10L, result.getId());
        verify(ticketMapper, never()).selectById(10L);
    }

    // ========== 2. evict → 下一次读拿到新值 ==========

    @Test
    public void testEvict_refetchReturnsNewValue() {
        // mock 数据：第一版工单（状态 NEW）
        TicketDO oldTicket = buildTicket(10L, "T202612260001").setStatus(0);
        when(ticketMapper.selectById(10L)).thenReturn(oldTicket);
        assertEquals(0, ticketCacheService.loadThroughLock(10L).getStatus());

        // 库里状态变更（1 已分配），但缓存还是旧的
        TicketDO newTicket = buildTicket(10L, "T202612260001").setStatus(1);
        when(ticketMapper.selectById(10L)).thenReturn(newTicket);
        // 未 evict 前读数仍是旧值（写时失效前的短暂窗口）
        assertEquals(0, ticketCacheService.loadThroughLock(10L).getStatus());

        // 调用：写时失效
        ticketCacheService.evict(10L);

        // 断言：evict 后下一次读回源，拿到新值
        assertEquals(1, ticketCacheService.loadThroughLock(10L).getStatus());
    }

    @Test
    public void testEvict_nullId_noop() {
        ticketCacheService.evict(null);
        assertEquals(0, cacheStore.size());
    }

    @Test
    public void testEvict_storeFailure_swallowed() {
        // 场景：Redis 删除失败 → 只记日志，不影响工单状态变更
        doThrow(new RuntimeException("redis down")).when(cacheStore).delete(10L);
        // 调用（不抛异常）
        ticketCacheService.evict(10L);
        verify(cacheStore).delete(10L);
    }

    // ========== 3. 穿透：空值标记（短 TTL 30s） ==========

    @Test
    public void testGet_notExists_cacheNullMarkerWithShortTtl() {
        // mock 数据：库里没有这张工单
        when(ticketMapper.selectById(999L)).thenReturn(null);

        // 调用：第一次读（miss → DB 也没有）
        TicketDO result = ticketCacheService.loadThroughLock(999L);

        // 断言：返回 null，并写入空值标记（TTL 30s）
        assertNull(result);
        assertEquals(TicketCacheService.NULL_MARKER, cacheStore.rawValue(999L));
        assertEquals(TicketCacheService.NULL_MARKER_TTL_SECONDS, cacheStore.ttlOf(999L));
        verify(ticketMapper, times(1)).selectById(999L);

        // 调用：第二次读（命中空值标记）
        assertNull(ticketCacheService.loadThroughLock(999L));
        verify(ticketMapper, times(1)).selectById(999L);
    }

    @Test
    public void testGet_notExistsThenCreated_evictClearsNullMarker() {
        // 场景：先查不存在的 id → 空值标记；随后工单创建（写操作应 evict）→ 下一次读能查到
        when(ticketMapper.selectById(999L)).thenReturn(null);
        assertNull(ticketCacheService.loadThroughLock(999L));
        assertEquals(TicketCacheService.NULL_MARKER, cacheStore.rawValue(999L));

        // 工单创建后 evict + 库里有了
        TicketDO created = buildTicket(999L, "T202612260999");
        when(ticketMapper.selectById(999L)).thenReturn(created);
        ticketCacheService.evict(999L);

        TicketDO result = ticketCacheService.loadThroughLock(999L);
        assertNotNull(result);
        assertEquals(999L, result.getId());
    }

    // ========== 4. 击穿：double-check ==========

    @Test
    public void testLoadThroughLock_doubleCheck_cacheFilledByConcurrentRequest() {
        // 场景：请求 A / B 同时 miss：
        // A 拿到锁 → 回源 DB → 回填缓存 → 释放锁；
        // B 拿到锁 → 二次检查缓存（命中 A 的回填）→ 不再查 DB。
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);

        // 模拟 A：loadThroughLock 回源并回填
        TicketDO first = ticketCacheService.loadThroughLock(10L);
        assertNotNull(first);
        verify(ticketMapper, times(1)).selectById(10L);

        // 模拟 B：拿到锁后调用 loadThroughLock → 二次检查命中缓存，不再查 DB
        TicketDO second = ticketCacheService.loadThroughLock(10L);
        assertNotNull(second);
        assertEquals(10L, second.getId());
        verify(ticketMapper, times(1)).selectById(10L);
    }

    @Test
    public void testGet_lock4jAnnotation() throws NoSuchMethodException {
        // 断言：回源加载器方法上有基座 @Lock4j（lock4j-redisson，不自研锁），锁 key 为 itsm:ticket:lock:{id}
        Method method = TicketCacheLoader.class.getMethod("load", Long.class);
        Lock4j lock4j = method.getAnnotation(Lock4j.class);
        assertNotNull(lock4j);
        assertEquals(1, lock4j.keys().length);
        assertEquals("'itsm:ticket:lock:' + #id", lock4j.keys()[0]);
        assertEquals(TicketCacheService.LOCK_EXPIRE_MILLIS, lock4j.expire());
        assertEquals(TicketCacheService.LOCK_ACQUIRE_TIMEOUT_MILLIS, lock4j.acquireTimeout());
        assertNotNull(TicketCacheService.LOCK_KEY_PREFIX);
    }

    @Test
    public void testGet_lockKeySpelEvaluatesToDocKey() throws NoSuchMethodException {
        // 断言：SpEL 表达式求值结果符合设计文档 §6.8.1 的 itsm:ticket:lock:{id}
        Method method = TicketCacheLoader.class.getMethod("load", Long.class);
        Lock4j lock4j = method.getAnnotation(Lock4j.class);
        var context = new org.springframework.context.expression.MethodBasedEvaluationContext(
                new TicketCacheLoader(), method, new Object[]{10L},
                new org.springframework.core.DefaultParameterNameDiscoverer());
        String key = new org.springframework.expression.spel.standard.SpelExpressionParser()
                .parseExpression(lock4j.keys()[0]).getValue(context, String.class);
        assertEquals("itsm:ticket:lock:10", key);
    }

    // ========== 5. 降级：缓存异常 / 内容损坏不阻断业务 ==========

    @Test
    public void testGet_cacheCorrupted_fallbackToDb() {
        // mock 数据：缓存里是损坏的 JSON
        cacheStore.set(10L, "not-a-json", 300);
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);

        // 调用
        TicketDO result = ticketCacheService.loadThroughLock(10L);

        // 断言：回源 DB 并重建缓存
        assertNotNull(result);
        assertEquals(10L, result.getId());
        verify(ticketMapper, times(1)).selectById(10L);
    }

    @Test
    public void testGet_cacheSetFailure_stillReturnsDbResult() {
        // 场景：回填时 Redis 写入失败 → 仍返回 DB 查询结果，不影响业务
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        doAnswer(invocation -> {
            throw new RuntimeException("redis down");
        }).when(cacheStore).set(org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.anyString(), anyLong());

        TicketDO result = ticketCacheService.loadThroughLock(10L);
        assertNotNull(result);
        assertEquals(10L, result.getId());
    }

    @Test
    public void testGet_hitCache_doesNotUseLoader() {
        // 场景：缓存命中时不走加锁加载器（读多写少，不应串行化）
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        ticketCacheService.loadThroughLock(10L);

        TicketDO result = ticketCacheService.get(10L);
        assertNotNull(result);
        assertEquals(10L, result.getId());
        // 没有注入 loader，get 走快路径命中缓存，不触发 DB
        verify(ticketMapper, times(1)).selectById(10L);
    }

    @Test
    public void testGet_lockTimeout_degradesToDirectLoad() {
        // 场景：回源锁被占用（lock4j 抛 LOCKED）→ 降级为直接回源，不让详情读失败
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        TicketCacheLoader failingLoader = org.mockito.Mockito.mock(TicketCacheLoader.class);
        when(failingLoader.load(10L)).thenThrow(new cn.iocoder.yudao.framework.common.exception.ServiceException(
                cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.LOCKED));
        org.springframework.test.util.ReflectionTestUtils.setField(ticketCacheService, "ticketCacheLoaderProvider",
                new org.springframework.beans.factory.support.StaticListableBeanFactory(
                        java.util.Map.of("ticketCacheLoader", failingLoader))
                        .getBeanProvider(TicketCacheLoader.class));

        TicketDO result = ticketCacheService.get(10L);

        assertNotNull(result);
        assertEquals(10L, result.getId());
    }

    @Test
    public void testGet_nullId_returnsNull() {
        assertNull(ticketCacheService.get(null));
        verify(ticketMapper, never()).selectById(org.mockito.ArgumentMatchers.any());
    }

    // ========== 6. 写时失效的事务语义：提交后才删 key ==========

    @Test
    public void testEvict_inTransaction_deferredToAfterCommit() {
        // 场景：在事务内调用 evict → 注册 afterCommit，提交前缓存还在，提交后才删除
        TicketDO ticket = buildTicket(10L, "T202612260001").setStatus(0);
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        ticketCacheService.loadThroughLock(10L);
        assertNotNull(cacheStore.rawValue(10L));

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            ticketCacheService.evict(10L);
            // 提交前：还没删（避免提交前删 key 被并发读回旧值回填）
            assertNotNull(cacheStore.rawValue(10L));
            // 模拟事务提交：触发 afterCommit
            org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
                    .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
            // 提交后：已删除
            assertNull(cacheStore.rawValue(10L));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    public void testEvict_inTransactionRollback_keepsCache() {
        // 场景：事务回滚 → afterCommit 不执行，缓存保留（DB 没变，不需要失效）
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        ticketCacheService.loadThroughLock(10L);

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            ticketCacheService.evict(10L);
            // 模拟回滚：只触发 afterCompletion(STATUS_ROLLED_BACK)，不触发 afterCommit
            org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCompletion(
                            org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK));
            assertNotNull(cacheStore.rawValue(10L));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    public void testGet_noStoreAvailable_fallbackToDb() {
        // 场景：单测切片没有缓存存储（ObjectProvider 拿不到 Bean）→ 直接查 DB，不阻断业务
        TicketCacheService serviceWithoutStore = new TicketCacheService();
        org.springframework.test.util.ReflectionTestUtils.setField(serviceWithoutStore, "ticketMapper", ticketMapper);
        TicketDO ticket = buildTicket(10L, "T202612260001");
        when(ticketMapper.selectById(10L)).thenReturn(ticket);

        TicketDO result = serviceWithoutStore.get(10L);
        assertNotNull(result);
        assertEquals(10L, result.getId());
        // evict 也不报错
        serviceWithoutStore.evict(10L);
    }

    // ========== 工具方法 ==========

    private static TicketDO buildTicket(Long id, String ticketNo) {
        TicketDO ticket = new TicketDO().setId(id).setTicketNo(ticketNo).setTitle("登录失败")
                .setPriority(1).setStatus(0);
        ticket.setTenantId(1L);
        return ticket;
    }

    /**
     * 内存版 {@link TicketCacheStore}：单测切片没有 Redis，用它验证缓存逻辑（含 TTL 记录）
     */
    static class InMemoryTicketCacheStore implements TicketCacheStore {

        private final Map<Long, Entry> entries = new ConcurrentHashMap<>();

        @Override
        public String get(Long id) {
            Entry entry = entries.get(id);
            return entry != null ? entry.value() : null;
        }

        @Override
        public void set(Long id, String value, long ttlSeconds) {
            entries.put(id, new Entry(value, ttlSeconds));
        }

        @Override
        public void delete(Long id) {
            entries.remove(id);
        }

        String rawValue(Long id) {
            Entry entry = entries.get(id);
            return entry != null ? entry.value() : null;
        }

        long ttlOf(Long id) {
            Entry entry = entries.get(id);
            return entry != null ? entry.ttlSeconds() : -1L;
        }

        int size() {
            return entries.size();
        }

        void clear() {
            entries.clear();
        }

        private record Entry(String value, long ttlSeconds) {
        }

    }

}
