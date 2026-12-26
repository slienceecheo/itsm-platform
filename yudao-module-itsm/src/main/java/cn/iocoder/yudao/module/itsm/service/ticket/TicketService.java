package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;

/**
 * ITSM 工单 Service 接口
 */
public interface TicketService {

    /**
     * 创建工单
     *
     * @param reporterId     提交人编号（一般取当前登录用户）
     * @param reporterDeptId 提交人部门编号（建单时快照）
     * @param createReqVO    创建信息
     * @return 工单编号
     */
    Long createTicket(Long reporterId, Long reporterDeptId, TicketCreateReqVO createReqVO);

    /**
     * 获得工单分页
     *
     * @param pageReqVO 分页查询
     * @return 工单分页
     */
    PageResult<TicketDO> getTicketPage(TicketPageReqVO pageReqVO);

    /**
     * 获得工单
     *
     * @param id 工单编号
     * @return 工单
     */
    TicketDO getTicket(Long id);

    /**
     * 更新工单状态（CAS：只有当前状态等于 from 时才更新为 to）
     *
     * @param id   工单编号
     * @param from 原状态
     * @param to   新状态
     */
    void updateTicketStatus(Long id, TicketStatusEnum from, TicketStatusEnum to);

}
