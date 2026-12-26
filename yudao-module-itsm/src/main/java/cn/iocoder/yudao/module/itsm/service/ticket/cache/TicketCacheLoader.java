package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import com.baomidou.lock.annotation.Lock4j;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 工单详情缓存的「回源加载器」：只负责在缓存 miss 时用基座 {@code @Lock4j} 锁住回源（设计文档 §6.8.1）
 *
 * 为什么单独一个 Bean：
 * <ol>
 *     <li>{@code @Lock4j} 是 AOP 代理，同类内部调用不经过代理；把带锁的方法放到独立 Bean，
 *         {@link TicketCacheService#get(Long)} 才能做到「命中缓存不加锁、只有 miss 才加锁」；</li>
 *     <li>如果直接在 {@code TicketCacheService#get} 上加锁，每次缓存命中都会去 Redis 抢锁，
 *         读多写少的详情接口会被无谓地串行化。</li>
 * </ol>
 *
 * 锁 key：{@code itsm:ticket:lock:{id}}（SpEL {@code 'itsm:ticket:lock:' + #id}），
 * 过期 10s（足够覆盖一次 DB 查询，异常时也能自动释放），等待锁最多 3s——
 * 并发 miss 时后到的请求等第一个请求回填完缓存，拿到锁后 {@link TicketCacheService#loadThroughLock(Long)}
 * 的二次检查直接命中缓存，不再查 DB。
 */
@Component
@Slf4j
public class TicketCacheLoader {

    @Resource
    private TicketCacheService ticketCacheService;

    /**
     * 加锁回源：拿到锁后调用 {@link TicketCacheService#loadThroughLock(Long)}（二次检查 + 查 DB + 回填）
     *
     * @param id 工单编号
     * @return 工单；不存在返回 null（同时写入 30s 空值标记）
     */
    @Lock4j(keys = {TicketCacheService.LOCK_KEY_SPEL}, expire = TicketCacheService.LOCK_EXPIRE_MILLIS,
            acquireTimeout = TicketCacheService.LOCK_ACQUIRE_TIMEOUT_MILLIS)
    public TicketDO load(Long id) {
        return ticketCacheService.loadThroughLock(id);
    }

}
