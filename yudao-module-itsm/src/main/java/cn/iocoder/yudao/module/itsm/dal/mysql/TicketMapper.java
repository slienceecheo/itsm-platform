package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;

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

}
