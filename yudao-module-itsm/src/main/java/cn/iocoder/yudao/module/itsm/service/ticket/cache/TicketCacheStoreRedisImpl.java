package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 工单详情缓存的 Redis 存储实现（设计文档 §6.8.1）
 *
 * KEY：{@code itsm:ticket:{tenantId}:{id}}；VALUE：工单 JSON（{@code TicketDO}）或空值标记（{@code __NULL__}）；
 * TTL：工单 5min、空值标记 30s（由 {@link TicketCacheService} 传入）。
 *
 * 与设计文档 §6.8.1 的**有意偏差**：文档写的 key 是 {@code itsm:ticket:{id}}（不含 tenantId）。
 * 这是多租户不安全的——工单表继承 {@code TenantBaseDO}，DB 查询由基座 MyBatis 租户拦截器自动过滤
 * {@code tenant_id = 当前租户}，而缓存路径绕过租户拦截器：只用 id 做 key 会让租户 B 读到租户 A 的缓存工单，
 * 且租户 B 对同 id 写入的空值标记（30s）会把租户 A 的工单「盖掉」。
 * 多租户隔离是平台硬约束，所以 key 必须带 {@code tenantId}：
 * <ul>
 *     <li>缓存命中只可能命中本租户的条目；</li>
 *     <li>空值标记按租户隔离，不会影响其它租户的视图。</li>
 * </ul>
 * 调用方 {@link TicketCacheService} 保证 tenantId 非空（没有租户上下文时不使用缓存）。
 */
@Component
@Slf4j
public class TicketCacheStoreRedisImpl implements TicketCacheStore {

    /**
     * 工单详情缓存 key 模板：{@code itsm:ticket:{tenantId}:{id}}（对设计文档 §6.8.1 的租户安全修正，见类注释）
     */
    static final String TICKET_CACHE_KEY_TEMPLATE = "itsm:ticket:%d:%d";

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public String get(Long tenantId, Long id) {
        return stringRedisTemplate.opsForValue().get(buildKey(tenantId, id));
    }

    @Override
    public void set(Long tenantId, Long id, String value, long ttlSeconds) {
        stringRedisTemplate.opsForValue().set(buildKey(tenantId, id), value, Duration.ofSeconds(ttlSeconds));
    }

    @Override
    public void delete(Long tenantId, Long id) {
        stringRedisTemplate.delete(buildKey(tenantId, id));
    }

    /**
     * 拼接缓存 key：{@code itsm:ticket:{tenantId}:{id}}
     *
     * @param tenantId 租户编号（非空）
     * @param id       工单编号
     * @return Redis key
     */
    public static String buildKey(Long tenantId, Long id) {
        return String.format(TICKET_CACHE_KEY_TEMPLATE, tenantId, id);
    }

}
