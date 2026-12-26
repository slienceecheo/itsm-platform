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
     * 身份校验：工单已分派处理人（{@code assignee_id} 非空）时，只有该处理人可以接单，否则抛
     * {@code TICKET_NOT_ASSIGNEE}；历史工单（未分派，{@code assignee_id} 为空）不校验，保持向后兼容。
     *
     * @param ticketId 工单编号
     * @param userId   接单人编号（必须是被分派的处理人）
     */
    void acceptTicket(Long ticketId, Long userId);

    /**
     * 分派：把「分派」节点的任务审批通过，并指定「处理」节点的处理人
     *
     * 流程侧：调用基座 {@code BpmTaskUpdateService#approveTask}，必须传
     * {@code nextAssignees = {handle: [assigneeUserId]}}——BPMN 的 handle 节点是
     * {@code candidateStrategy=34（审批人自选）}，不传会被基座拒绝
     * （{@code PROCESS_INSTANCE_APPROVE_USER_SELECT_ASSIGNEES_NOT_CONFIG}）。
     *
     * 业务侧：把处理人写回工单的 {@code assignee_id}（Task 4 留下的「没人写 assignee_id」在这里补齐），
     * 并清空上一次的接单时间（重新分派后需要重新接单）。
     *
     * 重复分派 / 流程不在分派节点抛 {@code TICKET_FLOW_TASK_NOT_EXISTS}；
     * 工单没有流程实例抛 {@code TICKET_FLOW_NOT_STARTED}；处理人不存在或已禁用抛 {@code TICKET_ASSIGNEE_INVALID}。
     *
     * @param ticketId       工单编号
     * @param assigneeUserId 处理人编号（写入 handle 节点任务的处理人）
     * @param operatorUserId 操作人编号（分派人，一般取当前登录用户；基座会校验是否为该任务的审批人）
     */
    void assignTicket(Long ticketId, Long assigneeUserId, Long operatorUserId);

    /**
     * 处理完成：把「处理」节点的任务审批通过，流程进入「验收」节点（工单投影为 3 待验收）
     *
     * 同时写入 {@code resolved_time}（SLA 按解决停表，设计文档 §6.4）。写解决时间要求此刻工单已是
     * 「待验收」——状态投影由监听器在同一事务内同步完成，所以审批通过后立刻写即可；若投影未完成
     * （理论上不会发生）则跳过写时间，不影响流程。
     *
     * @param ticketId       工单编号
     * @param operatorUserId 操作人编号（处理人；基座会校验是否为该任务的审批人）
     */
    void completeTicket(Long ticketId, Long operatorUserId);

    /**
     * 验收通过：把「验收」节点的任务审批通过，网关走「通过」分支 → 流程结束 → 工单 4 已关闭
     *
     * 显式写 {@code PROCESS_OUTCOME = APPROVED}（而不是省略变量走 BPMN 默认分支）：
     * 流程变量里若残留过 {@code REJECTED}（例如历史版本用网关驳回、人工改过变量），
     * 省略变量会让网关把「验收通过」判成驳回、又回到处理人。
     *
     * @param ticketId       工单编号
     * @param operatorUserId 操作人编号（提交人；验收节点 candidateStrategy=36 发起人，基座会校验）
     */
    void approveAcceptance(Long ticketId, Long operatorUserId);

    /**
     * 验收驳回：把「验收」节点的任务驳回，按 BPMN 的 {@code rejectReturnTaskId=handle} 退回处理人
     *
     * 投影：新 handle 任务创建 → 监听器把工单从 3 待验收 拉回 2 处理中，并清空 {@code resolved_time}
     * （SLA 恢复计时，设计文档 §6.4）。
     *
     * @param ticketId       工单编号
     * @param operatorUserId 操作人编号（提交人）
     * @param reason         驳回原因（必填，写入流程评论）
     */
    void rejectAcceptance(Long ticketId, Long operatorUserId, String reason);

    /**
     * 处理人退回重新分派：把「处理」节点的任务驳回，按 BPMN 的 {@code rejectReturnTaskId=assign}
     * 退回分派节点（工单回 1 已分配），并清空工单的处理人与接单时间，等重新分派
     *
     * @param ticketId       工单编号
     * @param operatorUserId 操作人编号（处理人）
     * @param reason         退回原因（必填，写入流程评论）
     */
    void rejectAssignment(Long ticketId, Long operatorUserId, String reason);

}
