package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.SlaStatusEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ITSM 工单 Mapper
 */
@Mapper
public interface TicketMapper extends BaseMapperX<TicketDO> {

    default TicketDO selectByTicketNo(String ticketNo) {
        return selectOne(TicketDO::getTicketNo, ticketNo);
    }

    /**
     * 按 Flowable 流程实例编号查询工单
     *
     * 说明：一个工单只对应一个流程实例，理论上唯一；但 process_instance_id 没有唯一索引，
     * 为避免脏数据导致 TooManyResultsException，取第 1 条。
     *
     * @param processInstanceId 流程实例编号
     * @return 工单
     */
    default TicketDO selectByProcessInstanceId(String processInstanceId) {
        return selectFirstOne(TicketDO::getProcessInstanceId, processInstanceId);
    }

    /**
     * CAS 条件更新状态：只有当前状态等于 fromStatus 时才更新为 toStatus
     *
     * 注意：必须用「实体」形式 update(entity, wrapper)，不能 update(null, wrapper) + wrapper.set(...)——
     * MyBatis-Plus 只在实体参数非空时才触发 MetaObjectHandler.updateFill（刷新 update_time / updater 审计字段）。
     * 参考基座 BpmOALeaveMapper#updateByIdAndStatus、NotifyMessageMapper#updateReadByIdsAndUserIdAndUserType
     *
     * @param id         工单编号
     * @param fromStatus 原状态（CAS 比较值）
     * @param toStatus   新状态
     * @return 更新行数；0 表示当前状态不是 fromStatus（并发已变更）或工单不存在
     */
    default int updateStatus(Long id, Integer fromStatus, Integer toStatus) {
        return update(new TicketDO().setStatus(toStatus), new LambdaUpdateWrapper<TicketDO>()
                .eq(TicketDO::getId, id)
                .eq(TicketDO::getStatus, fromStatus));
    }

    /**
     * 条件更新状态（幂等）：只有当前状态不等于 newStatus 时才更新
     *
     * 用于状态投影监听器：Flowable 可能重放事件，重复执行时影响 0 行，天然幂等（设计文档 §6.3）。
     * 同样使用「实体」形式触发 MetaObjectHandler.updateFill。
     *
     * @param id        工单编号
     * @param newStatus 新状态
     * @return 更新行数；0 表示状态已经是 newStatus 或工单不存在
     */
    default int updateStatusIfNotEqual(Long id, Integer newStatus) {
        return update(new TicketDO().setStatus(newStatus), new LambdaUpdateWrapper<TicketDO>()
                .eq(TicketDO::getId, id)
                .ne(TicketDO::getStatus, newStatus));
    }

    /**
     * 接单：CAS 1 已分配 → 2 处理中，同时写入接单时间
     *
     * @param id           工单编号
     * @param acceptedTime 接单时间
     * @return 更新行数；0 表示当前状态不是 1 已分配（已接单或未分配）
     */
    default int accept(Long id, LocalDateTime acceptedTime) {
        return update(new TicketDO().setStatus(TicketStatusEnum.PROCESSING.getStatus())
                        .setAcceptedTime(acceptedTime),
                new LambdaUpdateWrapper<TicketDO>()
                        .eq(TicketDO::getId, id)
                        .eq(TicketDO::getStatus, TicketStatusEnum.ASSIGNED.getStatus()));
    }

    /**
     * 分派：写入处理人，并清空上一次的接单时间（重新分派后要重新接单）
     *
     * 条件：工单不是「已关闭」——已关闭是终态，不能被流转动作改写（设计文档 §6.1 状态权威在 Flowable）。
     * 实体参数用 {@code new TicketDO().setAssigneeId(...)}，保留 MetaObjectHandler.updateFill；
     * {@code accepted_time} 需要置空，只能通过 wrapper.set 设置（实体形式会忽略 null 字段）。
     *
     * @param id         工单编号
     * @param assigneeId 处理人编号
     * @return 更新行数；0 表示工单已关闭或不存在
     */
    default int assign(Long id, Long assigneeId) {
        return update(new TicketDO().setAssigneeId(assigneeId), new LambdaUpdateWrapper<TicketDO>()
                .eq(TicketDO::getId, id)
                .ne(TicketDO::getStatus, TicketStatusEnum.CLOSED.getStatus())
                .set(TicketDO::getAcceptedTime, null));
    }

    /**
     * 退回重新分派：清空处理人 / 接单时间（工单回到「已分配」等重新分派）
     *
     * @param id 工单编号
     * @return 更新行数
     */
    default int clearAssignee(Long id) {
        return update(new TicketDO(), new LambdaUpdateWrapper<TicketDO>()
                .eq(TicketDO::getId, id)
                .ne(TicketDO::getStatus, TicketStatusEnum.CLOSED.getStatus())
                .set(TicketDO::getAssigneeId, null)
                .set(TicketDO::getAcceptedTime, null));
    }

    /**
     * 处理完成：写入解决时间（SLA 按解决停表，待验收期间暂停计时，见设计文档 §6.4）
     *
     * @param id           工单编号
     * @param resolvedTime 解决时间
     * @return 更新行数；0 表示当前不是「待验收」（状态投影尚未完成）
     */
    default int resolve(Long id, LocalDateTime resolvedTime) {
        return update(new TicketDO().setResolvedTime(resolvedTime), new LambdaUpdateWrapper<TicketDO>()
                .eq(TicketDO::getId, id)
                .eq(TicketDO::getStatus, TicketStatusEnum.PENDING_ACCEPT.getStatus()));
    }

    /**
     * 验收驳回：清空解决时间，SLA 恢复计时（回到「处理中」，见设计文档 §6.4）
     *
     * @param id 工单编号
     * @return 更新行数
     */
    default int clearResolvedTime(Long id) {
        return update(new TicketDO(), new LambdaUpdateWrapper<TicketDO>()
                .eq(TicketDO::getId, id)
                .eq(TicketDO::getStatus, TicketStatusEnum.PROCESSING.getStatus())
                .set(TicketDO::getResolvedTime, null));
    }

    /**
     * 关闭工单：任何非「已关闭」状态 → 4 已关闭，同时写入关闭时间（幂等）
     *
     * @param id         工单编号
     * @param closedTime 关闭时间
     * @return 更新行数；0 表示已经是已关闭或工单不存在
     */
    default int close(Long id, LocalDateTime closedTime) {
        return update(new TicketDO().setStatus(TicketStatusEnum.CLOSED.getStatus())
                        .setClosedTime(closedTime),
                new LambdaUpdateWrapper<TicketDO>()
                        .eq(TicketDO::getId, id)
                        .ne(TicketDO::getStatus, TicketStatusEnum.CLOSED.getStatus()));
    }

    // ========== SLA 扫描（Task 6，设计文档 §6.4） ==========

    /**
     * 查询「已超时」候选工单（按 id 游标分批）
     *
     * 口径：{@code sla_due_time < now}，且未解决（{@code resolved_time IS NULL}）、
     * 不在「待验收 / 已关闭」（待验收暂停、关闭停表），且尚未标记为「已超时」（{@code sla_status <> 2}）。
     *
     * @param lastId 上一批最后一条的 id（游标，首批传 0）
     * @param now    扫描时间
     * @param limit  单批条数
     * @return 候选工单列表（按 id 升序）
     */
    default List<TicketDO> selectOverdueSlaList(long lastId, LocalDateTime now, int limit) {
        return selectListLimitN(new LambdaQueryWrapperX<TicketDO>()
                .gt(TicketDO::getId, lastId)
                .isNotNull(TicketDO::getSlaDueTime)
                .lt(TicketDO::getSlaDueTime, now)
                .isNull(TicketDO::getResolvedTime)
                .notIn(TicketDO::getStatus, TicketStatusEnum.PENDING_ACCEPT.getStatus(),
                        TicketStatusEnum.CLOSED.getStatus())
                .ne(TicketDO::getSlaStatus, SlaStatusEnum.OVERDUE.getStatus())
                .orderByAsc(TicketDO::getId), limit);
    }

    /**
     * 查询「即将超时」候选工单（按 id 游标分批）
     *
     * 口径：{@code sla_due_time ∈ [now, warnUntil]}，且未解决、不在「待验收 / 已关闭」、
     * SLA 状态为「正常」（{@code sla_status = 0}，还没预警过）。
     * 注意：warnUntil 用所有规则中最大的提前量粗筛，具体某张工单是否落在它匹配规则的预警窗口内由 Service 再判断。
     *
     * @param lastId    上一批最后一条的 id（游标，首批传 0）
     * @param now       扫描时间（窗口下界，闭区间）
     * @param warnUntil 粗筛窗口上界（now + 最大预警分钟数，闭区间）
     * @param limit     单批条数
     * @return 候选工单列表（按 id 升序）
     */
    default List<TicketDO> selectWarningSlaList(long lastId, LocalDateTime now, LocalDateTime warnUntil, int limit) {
        return selectListLimitN(new LambdaQueryWrapperX<TicketDO>()
                .gt(TicketDO::getId, lastId)
                .ge(TicketDO::getSlaDueTime, now)
                .le(TicketDO::getSlaDueTime, warnUntil)
                .isNull(TicketDO::getResolvedTime)
                .notIn(TicketDO::getStatus, TicketStatusEnum.PENDING_ACCEPT.getStatus(),
                        TicketStatusEnum.CLOSED.getStatus())
                .eq(TicketDO::getSlaStatus, SlaStatusEnum.NORMAL.getStatus())
                .orderByAsc(TicketDO::getId), limit);
    }

    /**
     * 标记 SLA 即将超时（CAS 条件更新）：sla_status = 1
     *
     * 条件：当前 sla_status = 0（正常）、未解决、状态不是待验收/已关闭——
     * 并发扫描 / 扫描期间工单恰好被提交验收时，只有一个调用方能更新成功。
     * 用「实体」形式触发 MetaObjectHandler.updateFill 刷新审计字段。
     *
     * @param id 工单编号
     * @return 更新行数；0 表示状态已变化（已预警 / 已解决 / 已待验收或关闭）
     */
    default int markSlaWarning(Long id) {
        return update(new TicketDO().setSlaStatus(SlaStatusEnum.WARNING.getStatus()),
                new LambdaUpdateWrapper<TicketDO>()
                        .eq(TicketDO::getId, id)
                        .eq(TicketDO::getSlaStatus, SlaStatusEnum.NORMAL.getStatus())
                        .isNull(TicketDO::getResolvedTime)
                        .notIn(TicketDO::getStatus, TicketStatusEnum.PENDING_ACCEPT.getStatus(),
                                TicketStatusEnum.CLOSED.getStatus()));
    }

    /**
     * 标记 SLA 已超时（CAS 条件更新）：sla_status = 2
     *
     * 条件：当前 sla_status <> 2（正常或即将超时都可以升级为已超时）、未解决、状态不是待验收/已关闭。
     *
     * @param id 工单编号
     * @return 更新行数；0 表示已经是已超时 / 已解决 / 已待验收或关闭
     */
    default int markSlaOverdue(Long id) {
        return update(new TicketDO().setSlaStatus(SlaStatusEnum.OVERDUE.getStatus()),
                new LambdaUpdateWrapper<TicketDO>()
                        .eq(TicketDO::getId, id)
                        .ne(TicketDO::getSlaStatus, SlaStatusEnum.OVERDUE.getStatus())
                        .isNull(TicketDO::getResolvedTime)
                        .notIn(TicketDO::getStatus, TicketStatusEnum.PENDING_ACCEPT.getStatus(),
                                TicketStatusEnum.CLOSED.getStatus()));
    }

}
