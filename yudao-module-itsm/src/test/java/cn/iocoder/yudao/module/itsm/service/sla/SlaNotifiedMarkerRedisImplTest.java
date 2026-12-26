package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SlaNotifiedMarkerRedisImpl} 的单元测试类
 */
public class SlaNotifiedMarkerRedisImplTest extends BaseMockitoUnitTest {

    @InjectMocks
    private SlaNotifiedMarkerRedisImpl marker;

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @Test
    public void testMarkIfAbsent_firstTime() {
        // mock 数据：SET NX 成功
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("itsm:sla:notified:10:overdue", "1", Duration.ofDays(30)))
                .thenReturn(true);

        // 调用
        boolean result = marker.markIfAbsent(10L, SlaNotifyLevelEnum.OVERDUE);

        // 断言：key 格式严格为 itsm:sla:notified:{ticketId}:{level}（设计文档 §6.4）
        assertTrue(result);
        verify(valueOperations).setIfAbsent("itsm:sla:notified:10:overdue", "1", Duration.ofDays(30));
    }

    @Test
    public void testMarkIfAbsent_alreadyNotified() {
        // mock 数据：key 已存在 → SET NX 返回 false
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("itsm:sla:notified:10:warning", "1", Duration.ofDays(30)))
                .thenReturn(false);

        // 调用 + 断言
        assertFalse(marker.markIfAbsent(10L, SlaNotifyLevelEnum.WARNING));
    }

    @Test
    public void testMarkIfAbsent_nullReturnedByRedis() {
        // 场景：管道 / 事务模式下 setIfAbsent 可能返回 null → 视为「未抢到」不重复通知
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent("itsm:sla:notified:10:overdue", "1", Duration.ofDays(30)))
                .thenReturn(null);
        assertFalse(marker.markIfAbsent(10L, SlaNotifyLevelEnum.OVERDUE));
    }

    @Test
    public void testBuildKey() {
        assertEquals("itsm:sla:notified:10:warning", SlaNotifiedMarkerRedisImpl.buildKey(10L, SlaNotifyLevelEnum.WARNING));
        assertEquals("itsm:sla:notified:10:overdue", SlaNotifiedMarkerRedisImpl.buildKey(10L, SlaNotifyLevelEnum.OVERDUE));
    }

}
