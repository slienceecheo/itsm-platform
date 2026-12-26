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
 * 断言 Redis key 严格为 {@code itsm:ticket:{id}}，TTL 由调用方传入（工单 5min / 空值标记 30s）。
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
        when(valueOperations.get("itsm:ticket:10")).thenReturn("{\"id\":10}");

        assertEquals("{\"id\":10}", store.get(10L));
        verify(valueOperations).get("itsm:ticket:10");
    }

    @Test
    public void testGet_miss() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("itsm:ticket:999")).thenReturn(null);
        assertNull(store.get(999L));
    }

    @Test
    public void testSet() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        store.set(10L, "value", 300L);

        verify(valueOperations).set("itsm:ticket:10", "value", Duration.ofSeconds(300));
    }

    @Test
    public void testSet_nullMarkerShortTtl() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        store.set(999L, TicketCacheService.NULL_MARKER, TicketCacheService.NULL_MARKER_TTL_SECONDS);

        verify(valueOperations).set("itsm:ticket:999", "__NULL__", Duration.ofSeconds(30));
    }

    @Test
    public void testDelete() {
        store.delete(10L);
        verify(stringRedisTemplate).delete("itsm:ticket:10");
    }

    @Test
    public void testBuildKey() {
        assertEquals("itsm:ticket:10", TicketCacheStoreRedisImpl.buildKey(10L));
        assertEquals("itsm:ticket:0", TicketCacheStoreRedisImpl.buildKey(0L));
    }

}
