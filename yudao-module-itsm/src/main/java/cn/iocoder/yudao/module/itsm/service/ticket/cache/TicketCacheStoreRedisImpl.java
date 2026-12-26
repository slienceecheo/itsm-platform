package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 工单详情缓存的 Redis 存储实现（设计文档 §6.8.1）
 *
 * KEY：{@code itsm:ticket:{id}}；VALUE：工单 JSON（{@code TicketDO}）或空值标记（{@code __NULL__}）；
 * TTL：工单 5min、空值标记 30s（由 {@link TicketCacheService} 传入）。
 *
 * 说明：必须用 {@code TenantBaseDO} 的工单在同一个租户下才能查到，但缓存 key 沿用设计文档的
 * {@code itsm:ticket:{id}}（没有把 tenantId 拼进 key）——多租户下工单 id 全局唯一（主键自增），
 * 不存在跨租户撞 key 的问题；如果未来改成按租户分库再评估。
 */
@Component
@Slf4j
public class TicketCacheStoreRedisImpl implements TicketCacheStore {

    /**
     * 工单详情缓存 key 模板（设计文档 §6.8.1）
     */
    static final String TICKET_CACHE_KEY_TEMPLATE = "itsm:ticket:%d";

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public String get(Long id) {
        return stringRedisTemplate.opsForValue().get(buildKey(id));
    }

    @Override
    public void set(Long id, String value, long ttlSeconds) {
        stringRedisTemplate.opsForValue().set(buildKey(id), value, Duration.ofSeconds(ttlSeconds));
    }

    @Override
    public void delete(Long id) {
        stringRedisTemplate.delete(buildKey(id));
    }

    /**
     * 拼接缓存 key：{@code itsm:ticket:{id}}
     *
     * @param id 工单编号
     * @return Redis key
     */
    public static String buildKey(Long id) {
        return String.format(TICKET_CACHE_KEY_TEMPLATE, id);
    }

}
