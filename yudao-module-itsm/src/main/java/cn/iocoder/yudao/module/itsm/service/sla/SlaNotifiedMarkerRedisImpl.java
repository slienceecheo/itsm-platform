package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * SLA「已通知」标记的 Redis 实现
 *
 * KEY：{@code itsm:sla:notified:{ticketId}:{level}}（设计文档 §6.4），其中 level 为 warning / overdue；
 * VALUE："1"；TTL：30 天（远大于工单生命周期，避免 key 无限增长）。
 *
 * 用 {@code SET key value NX EX}（{@link StringRedisTemplate#opsForValue()} 的 setIfAbsent）保证原子性：
 * 并发写入时只有一个调用方拿到 true。
 */
@Component
@Slf4j
public class SlaNotifiedMarkerRedisImpl implements SlaNotifiedMarker {

    /**
     * 已通知标记 key 模板
     */
    static final String NOTIFIED_KEY_TEMPLATE = "itsm:sla:notified:%d:%s";
    /**
     * 已通知标记过期时间：30 天
     */
    private static final Duration NOTIFIED_KEY_TTL = Duration.ofDays(30);

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public boolean markIfAbsent(Long ticketId, SlaNotifyLevelEnum level) {
        String key = buildKey(ticketId, level);
        Boolean result = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", NOTIFIED_KEY_TTL);
        return Boolean.TRUE.equals(result);
    }

    /**
     * 拼接已通知标记 key：{@code itsm:sla:notified:{ticketId}:{level}}
     *
     * @param ticketId 工单编号
     * @param level    通知级别
     * @return Redis key
     */
    public static String buildKey(Long ticketId, SlaNotifyLevelEnum level) {
        return String.format(NOTIFIED_KEY_TEMPLATE, ticketId, level.getLevel());
    }

}
