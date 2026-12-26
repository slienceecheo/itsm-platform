package cn.iocoder.yudao.module.itsm.service.ticket.cache;

/**
 * 工单详情缓存的存储抽象（设计文档 §6.8.1）
 *
 * 把「缓存介质」（Redis）与「缓存逻辑」（击穿保护 / 穿透 / 写时失效）分开：
 * <ul>
 *     <li>生产实现：{@link TicketCacheStoreRedisImpl}（Redis key {@code itsm:ticket:{id}}，TTL 5min）；</li>
 *     <li>测试实现：内存版，单元测试切片没有 Redis，也能验证「miss 回填 / evict 后重读 / 空值标记 / double-check」。</li>
 * </ul>
 *
 * 约定：
 * - 读不到（key 不存在或已过期）返回 {@code null}；
 * - 空值标记也用 {@code set} 写入（值是空值标记），TTL 由调用方传入（短 TTL 30s，防穿透）。
 */
public interface TicketCacheStore {

    /**
     * 读取缓存值
     *
     * @param id 工单编号
     * @return 缓存的 JSON（或空值标记）；不存在返回 null
     */
    String get(Long id);

    /**
     * 写入缓存
     *
     * @param id  工单编号
     * @param value 缓存值（工单 JSON 或空值标记）
     * @param ttlSeconds 过期时间（秒）
     */
    void set(Long id, String value, long ttlSeconds);

    /**
     * 删除缓存（写时失效）
     *
     * @param id 工单编号
     */
    void delete(Long id);

}
