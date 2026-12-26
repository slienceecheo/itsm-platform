package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketCacheStoreRedisImpl} 的单元测试类（设计文档 §6.8.1）
 *
 * 断言 Redis key 为 {@code itsm:ticket:{tenantId}:{id}}（租户安全修正，见 {@link TicketCacheStoreRedisImpl} 类注释），
 * TTL 由调用方传入（工单 5min / 空值标记 30s）。
 */
public class TicketCacheStoreRedisImplTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketCacheStoreRedisImpl store;

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @Test
    public void testGet() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("itsm:ticket:1:10")).thenReturn("{\"id\":10}");

        assertEquals("{\"id\":10}", store.get(1L, 10L));
        verify(valueOperations).get("itsm:ticket:1:10");
    }

    @Test
    public void testGet_miss() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("itsm:ticket:1:999")).thenReturn(null);
        assertNull(store.get(1L, 999L));
    }

    @Test
    public void testSet() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        store.set(1L, 10L, "value", 300L);

        verify(valueOperations).set("itsm:ticket:1:10", "value", Duration.ofSeconds(300));
    }

    @Test
    public void testSet_nullMarkerShortTtl() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        store.set(1L, 999L, TicketCacheService.NULL_MARKER, TicketCacheService.NULL_MARKER_TTL_SECONDS);

        verify(valueOperations).set("itsm:ticket:1:999", "__NULL__", Duration.ofSeconds(30));
    }

    @Test
    public void testDelete() {
        store.delete(1L, 10L);
        verify(stringRedisTemplate).delete("itsm:ticket:1:10");
    }

    @Test
    public void testBuildKey_containsTenant() {
        // 断言：key 带租户前缀，租户之间不会互相命中 / 互相覆盖
        assertEquals("itsm:ticket:1:10", TicketCacheStoreRedisImpl.buildKey(1L, 10L));
        assertEquals("itsm:ticket:2:10", TicketCacheStoreRedisImpl.buildKey(2L, 10L));
        assertEquals("itsm:ticket:0:0", TicketCacheStoreRedisImpl.buildKey(0L, 0L));
    }

}
