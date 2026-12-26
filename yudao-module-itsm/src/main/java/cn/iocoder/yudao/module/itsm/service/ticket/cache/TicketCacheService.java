package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;

/**
 * 工单详情缓存 Service（设计文档 §6.8.1）
 *
 * <ul>
 *     <li>读：先查 Redis（key {@code itsm:ticket:{id}}，TTL 5min），miss 再回源 DB 并回填；</li>
 *     <li>写时失效：{@link #evict(Long)} 删除 key，下次读重建（不是更新，避免脏数据）；</li>
 *     <li>穿透：不存在的 id 也缓存空值标记（{@link #NULL_MARKER}），短 TTL 30s，防恶意刷不存在的 ID；</li>
 *     <li>击穿保护：miss 时用基座 {@code @Lock4j}（lock4j-redisson）锁住 {@code itsm:ticket:lock:{id}}，
 *         拿到锁后二次检查缓存（double-check {@link #loadThroughLock(Long)}），保证只有一个请求打到 DB；
 *         其余请求等锁（acquireTimeout=3000）后再二次检查，直接命中缓存返回。</li>
 * </ul>
 *
 * 分层：{@link TicketCacheStore} 管介质（生产 Redis、测试内存实现），本类管逻辑。
 * 原因：单元测试切片（{@code BaseDbUnitTest}）没有 Redis、@Lock4j 的 AOP 代理也不在切片里；
 * 把「二次检查 + 回源」放在 {@link #loadThroughLock(Long)}，测试可以直接模拟「拿到锁后二次检查」。
 *
 * 一致性：写时失效是「删除 key」而不是更新，接受「删除后下一次读可能拿到旧值」（短 TTL 5min 兜底）——
 * 工单不是金融数据。写操作落库后调用 {@link #evict(Long)}；有事务时延迟到提交后删除
 * （{@code TransactionSynchronization.afterCommit}），避免「提交前删 key、提交前又被另一个请求读回旧值回填」的窗口；
 * 无事务时立即删除。若事务回滚则不删除（DB 没变，缓存也不用失效）。
 */
@Service
@Slf4j
public class TicketCacheService {

    /**
     * 工单详情缓存 TTL：5 分钟（设计文档 §6.8.1）
     */
    public static final long TICKET_CACHE_TTL_SECONDS = 300L;
    /**
     * 空值标记 TTL：30 秒（设计文档 §6.8.1 穿透保护）
     */
    public static final long NULL_MARKER_TTL_SECONDS = 30L;
    /**
     * 空值标记：不存在的工单缓存这个值，避免缓存 null 无法区分「未缓存」
     */
    public static final String NULL_MARKER = "__NULL__";
    /**
     * 击穿保护锁的 key（设计文档 §6.8.1：{@code itsm:ticket:lock:{id}}）
     *
     * 注意：lock4j 的实际 Redis key 是 {@code lock4j:{prefix}:{spel}}（{@code LockInterceptor} 拼接）；
     * 这里按设计文档的语义命名锁，{@code itsm:ticket:lock:{id}} 作为锁 key。
     */
    public static final String LOCK_KEY_PREFIX = "itsm:ticket:lock:";
    /**
     * 击穿保护锁 key 的 SpEL 表达式（与 {@link #LOCK_KEY_PREFIX} 一致）
     */
    public static final String LOCK_KEY_SPEL = "'itsm:ticket:lock:' + #id";
    /**
     * 回源锁的过期时间（毫秒）：足够覆盖一次 DB 查询，异常时也能自动释放
     */
    public static final long LOCK_EXPIRE_MILLIS = 10_000L;
    /**
     * 等待锁的最长时间（毫秒）：并发请求等第一个请求回源完成后，二次检查直接命中缓存
     */
    public static final long LOCK_ACQUIRE_TIMEOUT_MILLIS = 3_000L;

    /**
     * 用 ObjectProvider 软依赖缓存存储：本模块的单测切片（{@code @Import(TicketServiceImpl.class)}）
     * 不装 Redis（没有 {@link TicketCacheStoreRedisImpl}），也没有显式导入缓存实现，
     * 此时 evict 是空操作，不影响既有测试；生产环境一定有 Redis 实现。
     */
    @Resource
    private ObjectProvider<TicketCacheStore> ticketCacheStoreProvider;

    @Resource
    private TicketMapper ticketMapper;

    /**
     * 回源加载器（带 {@code @Lock4j}，独立 Bean，软依赖：单测切片可不装）
     *
     * 命中缓存不加锁（读多写少，不串行化）；只有 miss 才经加载器加锁回源并二次检查。
     * 没有加载器时退化为直接 {@link #loadThroughLock(Long)}（不做分布式锁）。
     */
    @Resource
    private ObjectProvider<TicketCacheLoader> ticketCacheLoaderProvider;

    /**
     * 获取工单详情（带缓存 + 击穿保护 + 穿透保护）
     *
     * 读路径：
     * <ol>
     *     <li>先查缓存（命中工单 JSON 或空值标记直接返回，不加锁）；</li>
     *     <li>miss → {@link TicketCacheLoader#load(Long)}：{@code @Lock4j} 锁住 {@code itsm:ticket:lock:{id}}，
     *         拿到锁后走 {@link #loadThroughLock(Long)} 二次检查缓存（double-check）再查 DB 回填。</li>
     * </ol>
     * 并发 miss 时只有第一个请求打到 DB，其余请求等锁后二次检查直接命中缓存。
     *
     * @param id 工单编号
     * @return 工单；不存在返回 null（同时写入 30s 空值标记）
     */
    public TicketDO get(Long id) {
        if (id == null) {
            return null;
        }
        TicketCacheStore store = getCacheStore();
        if (store == null) {
            // 没装缓存介质（单测切片）：直接回源 DB，不阻断业务
            return ticketMapper.selectById(id);
        }
        // 1. 快路径：先查缓存（命中工单 JSON 或空值标记直接返回，不加锁）
        String cached = readQuietly(store, id);
        if (NULL_MARKER.equals(cached)) {
            return null;
        }
        if (cached != null) {
            TicketDO ticket = deserialize(id, cached);
            if (ticket != null) {
                return ticket;
            }
            // 缓存内容损坏：当作未命中，走加锁回源重建
        }
        // 2. 慢路径：miss → 加锁回源（拿到锁后 loadThroughLock 里二次检查缓存）
        TicketCacheLoader loader = ticketCacheLoaderProvider != null
                ? ticketCacheLoaderProvider.getIfAvailable() : null;
        if (loader == null) {
            return loadThroughLock(id);
        }
        try {
            return loader.load(id);
        } catch (cn.iocoder.yudao.framework.common.exception.ServiceException ex) {
            // 抢锁失败（lock4j 的 DefaultLockFailureStrategy 抛 LOCKED）：缓存是旁路，降级为直接回源 DB，
            // 不让「缓存击穿保护」把正常的详情读请求打成错误
            log.warn("[get][工单({}) 回源锁获取失败，降级为直接回源：{}]", id, ex.getMessage());
            return loadThroughLock(id);
        }
    }

    /**
     * 删除缓存（写时失效）
     *
     * 任何会修改 itsm_ticket 行的操作（状态变更 / 分派 / 接单 / 完成 / 验收 / 驳回 / SLA 标记）
     * 落库后都应调用本方法，让下一次读重建缓存。
     *
     * 「提交后删除」：有事务时注册 {@code afterCommit} 再删，避免事务提交前删 key 后
     * 另一个请求在提交前读回旧值回填（读写并发下 5min TTL 的旧值）。无事务时立即删除。
     *
     * @param id 工单编号
     */
    public void evict(Long id) {
        if (id == null) {
            return;
        }
        try {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        deleteQuietly(id);
                    }
                });
                return;
            }
            deleteQuietly(id);
        } catch (Exception ex) {
            // 注册同步器失败（极少见）：退化为立即删除，保证缓存尽量失效
            log.warn("[evict][工单({}) 注册提交后删除失败，退化为立即删除：{}]", id, ex.getMessage());
            deleteQuietly(id);
        }
    }

    /**
     * 删除缓存（吞掉异常：缓存是旁路，失败只记日志，不能回滚工单状态变更）
     *
     * @param id 工单编号
     */
    private void deleteQuietly(Long id) {
        TicketCacheStore store = getCacheStore();
        if (store == null) {
            return;
        }
        try {
            store.delete(id);
        } catch (Exception ex) {
            log.warn("[deleteQuietly][工单({}) 删除缓存失败：{}]", id, ex.getMessage());
        }
    }

    /**
     * 回源逻辑（拿到锁之后的二次检查）：先查缓存，miss 查 DB 回填，不存在写空值标记
     *
     * 说明：由 {@link TicketCacheLoader#load(Long)}（带 {@code @Lock4j} 的独立 Bean）调用；
     * 从 {@link #get(Long)} 抽出为包级方法，方便测试模拟「并发请求拿到锁后二次检查」。
     *
     * @param id 工单编号
     * @return 工单；不存在返回 null
     */
    TicketDO loadThroughLock(Long id) {
        TicketCacheStore store = getCacheStore();
        if (store == null) {
            // 没装缓存介质（单测切片）：直接回源 DB，不阻断业务
            return ticketMapper.selectById(id);
        }
        // 1. 二次检查缓存：第一个请求回源并回填后，后续请求直接命中（命中空值标记同样直接返回 null，防穿透）
        //    缓存读取失败（Redis 不可用）降级为未命中，继续回源 DB，不阻断业务
        String cached = readQuietly(store, id);
        if (NULL_MARKER.equals(cached)) {
            return null;
        }
        if (cached != null) {
            TicketDO ticket = deserialize(id, cached);
            if (ticket != null) {
                return ticket;
            }
            // 缓存内容损坏：当作未命中，回源重建
        }
        // 2. 查 DB
        TicketDO ticket = ticketMapper.selectById(id);
        // 3. 回填：存在则缓存 5min；不存在缓存空值标记 30s（防穿透）
        writeCache(store, id, ticket);
        return ticket;
    }

    /**
     * 读取缓存（吞掉异常：Redis 不可用时降级为未命中，继续回源 DB）
     *
     * @param store 缓存存储
     * @param id    工单编号
     * @return 缓存值；不存在 / 读取失败返回 null
     */
    private String readQuietly(TicketCacheStore store, Long id) {
        try {
            return store.get(id);
        } catch (Exception ex) {
            log.warn("[readQuietly][工单({}) 读取缓存失败，降级回源 DB：{}]", id, ex.getMessage());
            return null;
        }
    }

    /**
     * 取缓存存储（软依赖：没有则返回 null）
     *
     * @return 缓存存储；未装配返回 null
     */
    private TicketCacheStore getCacheStore() {
        return ticketCacheStoreProvider != null ? ticketCacheStoreProvider.getIfAvailable() : null;
    }

    /**
     * 反序列化缓存值
     *
     * @param id   工单编号
     * @param json 缓存 JSON
     * @return 工单；反序列化失败返回 null
     */
    private TicketDO deserialize(Long id, String json) {
        try {
            return JsonUtils.parseObject(json, TicketDO.class);
        } catch (Exception ex) {
            // 缓存内容损坏（例如老版本字段不兼容）：当作未命中，回源重建
            log.warn("[deserialize][工单({}) 缓存反序列化失败，回源重建：{}]", id, ex.getMessage());
            return null;
        }
    }

    /**
     * 写入缓存：存在写工单 JSON（TTL 5min），不存在写空值标记（TTL 30s）
     *
     * @param store  缓存存储
     * @param id     工单编号
     * @param ticket 工单（可空）
     */
    private void writeCache(TicketCacheStore store, Long id, TicketDO ticket) {
        try {
            if (ticket == null) {
                store.set(id, NULL_MARKER, NULL_MARKER_TTL_SECONDS);
                return;
            }
            store.set(id, Objects.requireNonNull(JsonUtils.toJsonString(ticket)), TICKET_CACHE_TTL_SECONDS);
        } catch (Exception ex) {
            // 回填失败只记录日志：已经查到数据，不影响本次返回
            log.warn("[writeCache][工单({}) 写入缓存失败：{}]", id, ex.getMessage());
        }
    }

}
