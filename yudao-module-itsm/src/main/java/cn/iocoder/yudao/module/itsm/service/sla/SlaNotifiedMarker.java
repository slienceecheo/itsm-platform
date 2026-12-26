package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;

/**
 * SLA「已通知」标记（Redis）：{@code itsm:sla:notified:{ticketId}:{level}}
 *
 * 为什么需要它（设计文档 §6.4）：
 * 1. 同一张工单的同一级别只通知一次——即使 {@code sla_status} 被人为重置回 0、或多实例同时扫描；
 * 2. Quartz 的 {@code @DisallowConcurrentExecution} 只防单实例并发，多实例要靠 Redis 标记 + 条件更新。
 *
 * 抽接口的原因：{@code BaseDbUnitTest} 的测试切片里没有 Redis（不引入 BaseDbAndRedisUnitTest 的重装配），
 * 单测里用 Mock 替身断言「标记过一次就不再通知」。
 */
public interface SlaNotifiedMarker {

    /**
     * 标记「已通知」，仅当此前没有标记时返回 true（SETNX 语义）
     *
     * @param ticketId 工单编号
     * @param level    通知级别
     * @return true 表示本次是第一次标记（可以发通知）；false 表示已经通知过
     */
    boolean markIfAbsent(Long ticketId, SlaNotifyLevelEnum level);

}
