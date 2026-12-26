package cn.iocoder.yudao.module.itsm.service.ticket.cache;

/**
 * 工单详情缓存的存储抽象（设计文档 §6.8.1）
 *
 * 把「缓存介质」（Redis）与「缓存逻辑」（击穿保护 / 穿透 / 写时失效）分开：
 * <ul>
 *     <li>生产实现：{@link TicketCacheStoreRedisImpl}（Redis key {@code itsm:ticket:{tenantId}:{id}}，TTL 5min）；</li>
 *     <li>测试实现：内存版，单元测试切片没有 Redis，也能验证「miss 回填 / evict 后重读 / 空值标记 / double-check」。</li>
 * </ul>
 *
 * 多租户：工单表继承 {@code TenantBaseDO}，DB 查询由基座 MyBatis 租户拦截器自动加 {@code tenant_id = ?}，
 * 而缓存路径绕过拦截器——所以 key 必须带租户编号（{@code itsm:ticket:{tenantId}:{id}}），
 * 否则租户 B 可能读到租户 A 的缓存工单，或用空值标记把租户 A 的工单「盖掉」。
 * 调用方 {@link TicketCacheService} 保证只传非空 tenantId（没有租户上下文时不走缓存）。
 *
 * 约定：
 * - 读不到（key 不存在或已过期）返回 {@code null}；
 * - 空值标记也用 {@code set} 写入（值是空值标记），TTL 由调用方传入（短 TTL 30s，防穿透）。
 */
public interface TicketCacheStore {

    /**
     * 读取缓存值
     *
     * @param tenantId 租户编号（非空）
     * @param id       工单编号
     * @return 缓存的 JSON（或空值标记）；不存在返回 null
     */
    String get(Long tenantId, Long id);

    /**
     * 写入缓存
     *
     * @param tenantId   租户编号（非空）
     * @param id         工单编号
     * @param value      缓存值（工单 JSON 或空值标记）
     * @param ttlSeconds 过期时间（秒）
     */
    void set(Long tenantId, Long id, String value, long ttlSeconds);

    /**
     * 删除缓存（写时失效）
     *
     * @param tenantId 租户编号（非空）
     * @param id       工单编号
     */
    void delete(Long tenantId, Long id);

}
