package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import com.baomidou.lock.annotation.Lock4j;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * SLA 通知分发器：锁 + 「已通知」标记 + 发送通知
 *
 * 防重设计（设计文档 §6.4）分三层：
 * 1. 第一层（最可靠）：SLA 状态用 CAS 条件更新，多实例同时扫描也只有一个实例能把状态改成功；
 * 2. 第二层：{@link Lock4j}（lock4j-redisson）按「工单 + 通知级别」加锁，锁住「通知」这一步，
 *    防止同一张工单的同一级别被并发通知；级别进 key 是必须的——预警（warning）和超时（overdue）
 *    是同一张工单的两次独立通知，若共用一把锁，后到的那次会抢锁失败（acquireTimeout=0）被丢弃；
 * 3. 第三层：Redis「已通知」标记 {@code itsm:sla:notified:{ticketId}:{level}}，同一级别只通知一次
 *    （即使 sla_status 被重置回 0 再扫一遍，也不会重复通知）。
 *
 * 通知是旁路：发送失败只记录日志，不回滚 SLA 状态（状态是事实，通知是尽力而为）。
 */
@Component
@Slf4j
public class SlaNotifyDispatcher {

    /**
     * 通知锁的过期时间（毫秒）：足够覆盖两次站内信写入，异常时也能自动释放
     */
    public static final long NOTIFY_LOCK_EXPIRE_MILLIS = 30_000L;

    @Resource
    private SlaNotifiedMarker slaNotifiedMarker;

    @Resource
    private SlaNotifier slaNotifier;

    /**
     * 分发一条 SLA 通知：先占「已通知」标记，再发送
     *
     * 锁 key 包含工单编号 + 通知级别（{@code #ticket.id + ':' + #level.getLevel()}）：
     * 同一张工单的 warning 与 overdue 是两次独立通知，不能互相争抢同一把锁。
     *
     * @param ticket 工单（slaStatus 已被置为目标级别）
     * @param level  通知级别
     */
    @Lock4j(keys = {"#ticket.id + ':' + #level.getLevel()"}, expire = NOTIFY_LOCK_EXPIRE_MILLIS,
            acquireTimeout = 0)
    public void dispatch(TicketDO ticket, SlaNotifyLevelEnum level) {
        // 1. 已通知标记：同一工单 + 同一级别只通知一次
        if (!markNotifiedIfAbsent(ticket.getId(), level)) {
            log.info("[dispatch][工单({}) 级别({}) 已通知过，跳过重复通知]", ticket.getId(), level.getLevel());
            return;
        }
        // 2. 发送通知（失败只记录日志，不影响其它工单的扫描）
        try {
            slaNotifier.notify(ticket, level);
        } catch (Exception ex) {
            log.error("[dispatch][工单({}) 级别({}) SLA 通知发送失败]", ticket.getId(), level.getLevel(), ex);
        }
    }

    /**
     * 占「已通知」标记
     *
     * Redis 不可用时退化为「数据库 CAS 防重」：返回 true 继续通知（此时只有抢到 CAS 的实例会走到这里），
     * 避免因为 Redis 故障导致超时工单一张都通知不出去。
     *
     * @param ticketId 工单编号
     * @param level    通知级别
     * @return true 表示本次是第一次通知
     */
    private boolean markNotifiedIfAbsent(Long ticketId, SlaNotifyLevelEnum level) {
        try {
            return slaNotifiedMarker.markIfAbsent(ticketId, level);
        } catch (Exception ex) {
            log.warn("[markNotifiedIfAbsent][工单({}) 级别({}) 写入已通知标记失败，降级为 CAS 防重]",
                    ticketId, level.getLevel(), ex);
            return true;
        }
    }

}
