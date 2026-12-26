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

    /**
     * 接单：处理人接单，工单状态 1 已分配 → 2 处理中，并写入接单时间
     *
     * 「接单」是工单自己的动作，不是 Flowable 事件（设计文档 §6.3）：Flowable 在处理节点上
     * 没有「开始处理」事件，所以在「已分配」和「处理中」之间用这个动作过渡。
     *
     * CAS 条件更新：只有当前状态是「已分配」才更新为「处理中」；工单不存在抛 {@code TICKET_NOT_EXISTS}，
     * 状态不是「已分配」（如重复接单、并发接单）抛 {@code TICKET_STATUS_CHANGED}。
     *
     * @param ticketId 工单编号
     * @param userId   接单人编号（Task 5 会校验是否为被分派人；本任务先透传）
     */
    void acceptTicket(Long ticketId, Long userId);

}
