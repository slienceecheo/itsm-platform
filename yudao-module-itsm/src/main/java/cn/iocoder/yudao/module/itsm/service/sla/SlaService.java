package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.module.itsm.controller.admin.sla.vo.SlaRuleSaveReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ITSM SLA Service 接口
 *
 * 两部分职责（设计文档 §6.4）：
 * 1. SLA 规则的配置（增删改查）；规则 = 分类 + 优先级 → 解决时限 + 预警提前量
 * 2. SLA 扫描：由 Quartz {@code slaScanJob} 每分钟调用 {@link #scanOnce(LocalDateTime)}
 */
public interface SlaService {

    /**
     * 执行一次 SLA 扫描（口径见设计文档 §6.4）
     *
     * 扫描条件（**排除 3 待验收 / 4 已关闭**，即待验收期间暂停、关闭后不再计时）：
     * 1. 已超时：{@code sla_due_time < now} 且 {@code sla_status <> 2} → {@code sla_status = 2} + 通知；
     * 2. 即将超时：{@code sla_due_time ∈ [now, now + warn]} 且 {@code sla_status = 0} → {@code sla_status = 1} + 通知；
     *    其中 warn 取自工单匹配的 SLA 规则（{@code warn_minutes_before}）。
     *
     * 预警依赖规则：**无匹配规则（或该规则 {@code warn_minutes_before <= 0}，或没有任何
     * {@code warn_minutes_before > 0} 的规则）时不发预警**；超时仍由 scanOverdue 处理（超时只看
     * {@code sla_due_time < now}，不依赖规则，规则被删后已有截止时间的工单照样会标记超时）。
     *
     * 分批：每批 {@code yudao.itsm.sla.scan-batch-size} 条（默认 200，按 id 游标翻页，避免 LIMIT OFFSET 深分页），
     * 循环扫描直到没有候选（有最大批次保护）。
     *
     * @param now 扫描时间（便于测试注入；为 null 时取当前时间）
     * @return 处理条数（sla_status 真正发生变化的工单数）
     */
    int scanOnce(LocalDateTime now);

    /**
     * 计算工单的 SLA 截止时间：{@code baseTime + durationMinutes}
     *
     * 建单时调用：按 (categoryId, priority) 匹配 SLA 规则，命中则返回截止时间；
     * 未命中（或规则时限非法）返回 null，表示这张工单没有 SLA（后续扫描不会处理它）。
     *
     * @param categoryId 分类编号（可为 null）
     * @param priority   优先级（可为 null）
     * @param baseTime   起算时间（建单时间）
     * @return SLA 截止时间；无匹配规则返回 null
     */
    LocalDateTime calculateSlaDueTime(Long categoryId, Integer priority, LocalDateTime baseTime);

    /**
     * 按「分类 + 优先级」查询匹配的 SLA 规则
     *
     * @param categoryId 分类编号
     * @param priority   优先级
     * @return SLA 规则；任一参数为空或没有匹配规则时返回 null
     */
    SlaRuleDO getRule(Long categoryId, Integer priority);

    // ========== SLA 规则的配置 ==========

    /**
     * 创建 SLA 规则
     *
     * @param createReqVO 创建信息
     * @return 规则编号
     */
    Long createSlaRule(SlaRuleSaveReqVO createReqVO);

    /**
     * 更新 SLA 规则
     *
     * 注意：只影响之后创建的工单——历史工单的 {@code sla_due_time} 是建单时的快照，不随规则变化。
     *
     * @param updateReqVO 更新信息
     */
    void updateSlaRule(SlaRuleSaveReqVO updateReqVO);

    /**
     * 删除 SLA 规则
     *
     * @param id 规则编号
     */
    void deleteSlaRule(Long id);

    /**
     * 获得 SLA 规则
     *
     * @param id 规则编号
     * @return SLA 规则
     */
    SlaRuleDO getSlaRule(Long id);

    /**
     * 获得全部 SLA 规则（按编号升序）
     *
     * @return SLA 规则列表
     */
    List<SlaRuleDO> getSlaRuleList();

}
