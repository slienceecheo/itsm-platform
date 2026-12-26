package cn.iocoder.yudao.module.itsm.service.sla;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.module.itsm.controller.admin.sla.vo.SlaRuleSaveReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.SlaRuleMapper;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import cn.iocoder.yudao.module.itsm.enums.SlaStatusEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.mq.TicketEvent;
import cn.iocoder.yudao.module.itsm.mq.TicketEventPublisher;
import cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.SLA_RULE_DUPLICATE;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.SLA_RULE_NOT_EXISTS;

/**
 * ITSM SLA Service 实现类
 *
 * 扫描口径（设计文档 §6.4）：
 * - SLA 按「解决」停表：候选只查 {@code resolved_time IS NULL} 且 {@code status NOT IN (3 待验收, 4 已关闭)}
 *   （待验收期间暂停；关闭后不再计时）
 * - 已超时：{@code sla_due_time < now} 且 {@code sla_status <> 2} → 2 已超时 + 通知
 * - 即将超时：{@code sla_due_time ∈ [now, now + warn]} 且 {@code sla_status = 0} → 1 即将超时 + 通知；
 *   warn 取工单匹配的 SLA 规则（{@code warn_minutes_before}），无匹配规则不预警
 * - 状态变更一律 CAS 条件更新，多实例并发扫描也只有一个实例能把状态改成功并触发通知
 * - 不改派处理人（设计文档 §6.4：改派会污染「按处理人排行」的报表口径）
 */
@Service
@Validated
@Slf4j
public class SlaServiceImpl implements SlaService {

    /**
     * 默认单批扫描条数，可用配置项 {@code yudao.itsm.sla.scan-batch-size} 覆盖
     */
    private static final int DEFAULT_SCAN_BATCH_SIZE = 200;
    /**
     * 单次扫描的最大批次数（防御性上限：正常按 id 游标推进必然终止，这里只是避免异常数据下扫太久）
     */
    private static final int MAX_SCAN_BATCHES = 1000;

    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private SlaRuleMapper slaRuleMapper;

    @Resource
    private SlaNotifyDispatcher slaNotifyDispatcher;

    /**
     * 工单事件发布器（可选）：SLA 状态变化后发「工单已更新」，让 ES 索引里的 slaStatus 不再是旧值
     * （db 搜索不需要；没有发布器时跳过，SLA 扫描不受影响）
     */
    @Resource
    private ObjectProvider<TicketEventPublisher> ticketEventPublisherProvider;

    /**
     * 工单详情缓存（可选，软依赖）：SLA 状态标记后写时失效（设计文档 §6.8.1）
     *
     * 用 ObjectProvider 软依赖：单测切片（@Import(SlaServiceImpl.class, SlaNotifyDispatcher.class)）
     * 不装缓存 / Redis，没有缓存服务时跳过 evict。
     */
    @Resource
    private ObjectProvider<TicketCacheService> ticketCacheServiceProvider;

    /**
     * 单批扫描条数（避免一次扫全部工单）
     */
    @Value("${yudao.itsm.sla.scan-batch-size:200}")
    private int scanBatchSize = DEFAULT_SCAN_BATCH_SIZE;

    // ========== SLA 扫描 ==========

    @Override
    @DataPermission(enable = false) // SLA 扫描是系统任务：即使当前线程有登录用户（如测试 / 手动触发），也必须扫全部工单
    public int scanOnce(LocalDateTime now) {
        LocalDateTime scanTime = now != null ? now : LocalDateTime.now();
        int processed = scanOverdue(scanTime);
        processed += scanWarning(scanTime);
        return processed;
    }

    /**
     * 扫描「已超时」工单：sla_due_time &lt; now 且 sla_status &lt;&gt; 2 → sla_status = 2 + 通知
     *
     * @param now 扫描时间
     * @return 状态发生变化的工单数
     */
    private int scanOverdue(LocalDateTime now) {
        int processed = 0;
        long lastId = 0L;
        for (int batch = 0; batch < MAX_SCAN_BATCHES; batch++) {
            List<TicketDO> tickets = ticketMapper.selectOverdueSlaList(lastId, now, scanBatchSize);
            if (CollUtil.isEmpty(tickets)) {
                break;
            }
            for (TicketDO ticket : tickets) {
                lastId = ticket.getId();
                // CAS 条件更新：只有 sla_status 还不是「已超时」且状态仍不是待验收/已关闭时才更新成功
                if (ticketMapper.markSlaOverdue(ticket.getId()) == 0) {
                    continue;
                }
                processed++;
                ticket.setSlaStatus(SlaStatusEnum.OVERDUE.getStatus());
                evictTicketCacheQuietly(ticket.getId());
                publishUpdatedQuietly(ticket);
                notifyQuietly(ticket, SlaNotifyLevelEnum.OVERDUE);
            }
            if (tickets.size() < scanBatchSize) {
                break;
            }
        }
        return processed;
    }

    /**
     * 扫描「即将超时」工单：sla_due_time ∈ [now, now + warn] 且 sla_status = 0 → sla_status = 1 + 通知
     *
     * warn 来自工单匹配的 SLA 规则；先按所有规则中最大的 warn 粗筛候选，再按每张工单匹配到的规则精确判断，
     * 这样每条规则都可以有不同的预警提前量，且 SQL 只扫一个很小的 due_time 范围。
     *
     * @param now 扫描时间
     * @return 状态发生变化的工单数
     */
    private int scanWarning(LocalDateTime now) {
        List<SlaRuleDO> rules = slaRuleMapper.selectListOrderById();
        if (CollUtil.isEmpty(rules)) {
            return 0;
        }
        Map<RuleKey, Integer> warnMinutesMap = new HashMap<>();
        int maxWarnMinutes = 0;
        for (SlaRuleDO rule : rules) {
            int warnMinutes = rule.getWarnMinutesBefore() != null ? Math.max(rule.getWarnMinutesBefore(), 0) : 0;
            warnMinutesMap.put(new RuleKey(rule.getCategoryId(), rule.getPriority()), warnMinutes);
            maxWarnMinutes = Math.max(maxWarnMinutes, warnMinutes);
        }
        if (maxWarnMinutes <= 0) {
            return 0;
        }
        int processed = 0;
        long lastId = 0L;
        LocalDateTime warnUntil = now.plusMinutes(maxWarnMinutes);
        for (int batch = 0; batch < MAX_SCAN_BATCHES; batch++) {
            List<TicketDO> tickets = ticketMapper.selectWarningSlaList(lastId, now, warnUntil, scanBatchSize);
            if (CollUtil.isEmpty(tickets)) {
                break;
            }
            for (TicketDO ticket : tickets) {
                lastId = ticket.getId();
                // 1. 按工单匹配的规则算它自己的预警窗口（无匹配规则 / 提前量为 0 → 不预警）
                Integer warnMinutes = warnMinutesMap.get(new RuleKey(ticket.getCategoryId(), ticket.getPriority()));
                if (warnMinutes == null || warnMinutes <= 0) {
                    continue;
                }
                // 2. 超出该工单自己的预警窗口（在 maxWarn 粗筛范围内，但不在它匹配规则的窗口内）→ 跳过
                if (ticket.getSlaDueTime() == null || ticket.getSlaDueTime().isAfter(now.plusMinutes(warnMinutes))) {
                    continue;
                }
                // 3. CAS 条件更新：只有 sla_status 还是「正常」且状态仍有效时才更新成功
                if (ticketMapper.markSlaWarning(ticket.getId()) == 0) {
                    continue;
                }
                processed++;
                ticket.setSlaStatus(SlaStatusEnum.WARNING.getStatus());
                evictTicketCacheQuietly(ticket.getId());
                publishUpdatedQuietly(ticket);
                notifyQuietly(ticket, SlaNotifyLevelEnum.WARNING);
            }
            if (tickets.size() < scanBatchSize) {
                break;
            }
        }
        return processed;
    }

    /**
     * 发送 SLA 通知（旁路，任何异常只记录日志，不影响扫描与状态落库）
     *
     * 常见「异常」都是预期内的：多实例抢 @Lock4j 失败（ServiceException LOCKED）、
     * 站内信模板未初始化（Task 8 负责）、Redis 不可用等，因此用 warn 而不是 error。
     *
     * @param ticket 工单
     * @param level  通知级别
     */
    private void notifyQuietly(TicketDO ticket, SlaNotifyLevelEnum level) {
        try {
            slaNotifyDispatcher.dispatch(ticket, level);
        } catch (Exception ex) {
            log.warn("[notifyQuietly][工单({}) 级别({}) SLA 通知未发送：{}]",
                    ticket.getId(), level.getLevel(), ex.getMessage());
        }
    }

    /**
     * 写时失效：删除工单详情缓存（设计文档 §6.8.1；缓存是旁路，没有缓存服务 / 异常都跳过）
     *
     * @param ticketId 工单编号
     */
    private void evictTicketCacheQuietly(Long ticketId) {
        if (ticketCacheServiceProvider == null) {
            return;
        }
        TicketCacheService cacheService = ticketCacheServiceProvider.getIfAvailable();
        if (cacheService == null) {
            return;
        }
        try {
            cacheService.evict(ticketId);
        } catch (Exception ex) {
            log.warn("[evictTicketCacheQuietly][工单({}) 删除详情缓存失败：{}]", ticketId, ex.getMessage());
        }
    }

    /**
     * 发布「工单已更新」事件（SLA 状态变化 → 搜索索引里的 slaStatus 跟上；失败只记日志）
     *
     * 与通知一样是旁路：没有发布器（单测切片 / 未装 MQ）或发送失败都不影响扫描与状态落库。
     *
     * @param ticket 工单（slaStatus 已更新）
     */
    private void publishUpdatedQuietly(TicketDO ticket) {
        if (ticketEventPublisherProvider == null) {
            return;
        }
        TicketEventPublisher publisher = ticketEventPublisherProvider.getIfAvailable();
        if (publisher == null) {
            return;
        }
        try {
            publisher.publishAfterCommit(TicketEvent.of(TicketEventTypeEnum.TICKET_UPDATED, ticket, null));
        } catch (Exception ex) {
            log.warn("[publishUpdatedQuietly][工单({}) SLA 状态变更事件未发送：{}]", ticket.getId(), ex.getMessage());
        }
    }

    // ========== 规则匹配 ==========

    @Override
    public LocalDateTime calculateSlaDueTime(Long categoryId, Integer priority, LocalDateTime baseTime) {
        if (baseTime == null) {
            return null;
        }
        SlaRuleDO rule = getRule(categoryId, priority);
        if (rule == null || rule.getDurationMinutes() == null || rule.getDurationMinutes() <= 0) {
            return null;
        }
        return baseTime.plusMinutes(rule.getDurationMinutes());
    }

    @Override
    public SlaRuleDO getRule(Long categoryId, Integer priority) {
        if (categoryId == null || priority == null) {
            return null;
        }
        return slaRuleMapper.selectByCategoryIdAndPriority(categoryId, priority);
    }

    // ========== SLA 规则配置 ==========

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createSlaRule(SlaRuleSaveReqVO createReqVO) {
        // 1. 校验 (categoryId, priority) 唯一
        validateSlaRuleUnique(null, createReqVO.getCategoryId(), createReqVO.getPriority());
        // 2. 插入
        SlaRuleDO rule = BeanUtils.toBean(createReqVO, SlaRuleDO.class);
        slaRuleMapper.insert(rule);
        return rule.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateSlaRule(SlaRuleSaveReqVO updateReqVO) {
        // 1. 校验存在 + 唯一
        validateSlaRuleExists(updateReqVO.getId());
        validateSlaRuleUnique(updateReqVO.getId(), updateReqVO.getCategoryId(), updateReqVO.getPriority());
        // 2. 更新
        SlaRuleDO updateObj = BeanUtils.toBean(updateReqVO, SlaRuleDO.class);
        slaRuleMapper.updateById(updateObj);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteSlaRule(Long id) {
        // 校验存在后逻辑删除（只影响之后创建的工单，历史工单 sla_due_time 是建单快照）
        validateSlaRuleExists(id);
        slaRuleMapper.deleteById(id);
    }

    @Override
    public SlaRuleDO getSlaRule(Long id) {
        return slaRuleMapper.selectById(id);
    }

    @Override
    public List<SlaRuleDO> getSlaRuleList() {
        return slaRuleMapper.selectListOrderById();
    }

    /**
     * 校验 SLA 规则存在
     *
     * @param id 规则编号
     * @return SLA 规则
     */
    private SlaRuleDO validateSlaRuleExists(Long id) {
        SlaRuleDO rule = id != null ? slaRuleMapper.selectById(id) : null;
        if (rule == null) {
            throw exception(SLA_RULE_NOT_EXISTS);
        }
        return rule;
    }

    /**
     * 校验同一租户下 (categoryId, priority) 的规则唯一
     *
     * @param id         排除的规则编号（新增时为 null）
     * @param categoryId 分类编号
     * @param priority   优先级
     */
    private void validateSlaRuleUnique(Long id, Long categoryId, Integer priority) {
        SlaRuleDO conflict = id == null
                ? slaRuleMapper.selectByCategoryIdAndPriority(categoryId, priority)
                : slaRuleMapper.selectByCategoryIdAndPriorityExcludeId(id, categoryId, priority);
        if (conflict != null) {
            throw exception(SLA_RULE_DUPLICATE);
        }
    }

    /**
     * 规则匹配键：分类 + 优先级
     */
    private record RuleKey(Long categoryId, Integer priority) {
    }

}
