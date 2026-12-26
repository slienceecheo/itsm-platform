package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * ITSM 工单 Mapper
 */
@Mapper
public interface TicketMapper extends BaseMapperX<TicketDO> {

    default TicketDO selectByTicketNo(String ticketNo) {
        return selectOne(TicketDO::getTicketNo, ticketNo);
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

}
