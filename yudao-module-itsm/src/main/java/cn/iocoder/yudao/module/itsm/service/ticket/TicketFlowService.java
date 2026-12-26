package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;

/**
 * ITSM 工单流程 Service 接口
 *
 * 负责把工单接入基座 BPM（Flowable）：发起流程实例。
 * 工单状态是流程事件的投影，由监听器回写（Task 4），本接口只做「发起」。
 *
 * @see <a href="docs/superpowers/specs/2026-12-26-itsm-design.md">设计文档 §6.1 / §6.2</a>
 */
public interface TicketFlowService {

    /**
     * 流程定义的标识：BPMN 见 resources/bpmn/itsm_ticket_flow.bpmn20.xml
     */
    String PROCESS_DEFINITION_KEY = "itsm_ticket_flow";

    /**
     * 流程变量 - 工单编号
     */
    String VARIABLE_TICKET_ID = "ticketId";
    /**
     * 流程变量 - 优先级
     */
    String VARIABLE_PRIORITY = "priority";
    /**
     * 流程变量 - 分类编号
     */
    String VARIABLE_CATEGORY_ID = "categoryId";
    /**
     * 流程变量 - 租户编号
     */
    String VARIABLE_TENANT_ID = "tenantId";
    /**
     * 流程变量 - 验收结果（BPMN 网关使用）
     *
     * 验收接口写入 {@link #OUTCOME_APPROVED} / {@link #OUTCOME_REJECTED}；
     * 使用 PROCESS_ 前缀，属于基座 {@code FlowableUtils#isReservedVariable} 的保留变量，不会被当成表单字段。
     * 发起时不写入：未设置时网关走默认连线（验收通过），见 BPMN 的 acceptGateway。
     */
    String VARIABLE_OUTCOME = "PROCESS_OUTCOME";
    /**
     * 验收结果 - 通过（流程结束）
     */
    String OUTCOME_APPROVED = "APPROVED";
    /**
     * 验收结果 - 驳回（回到处理人）
     */
    String OUTCOME_REJECTED = "REJECTED";

    /**
     * 任务节点标识 - 分派
     */
    String TASK_DEFINE_KEY_ASSIGN = "assign";
    /**
     * 任务节点标识 - 处理
     */
    String TASK_DEFINE_KEY_HANDLE = "handle";
    /**
     * 任务节点标识 - 验收
     */
    String TASK_DEFINE_KEY_ACCEPT = "accept";

    /**
     * 发起工单流程实例
     *
     * 流程变量：{ticketId, priority, categoryId, tenantId}；
     * 业务标识 businessKey = 工单编号，便于按工单反查流程实例。
     *
     * @param ticket 工单（需已入库，id 非空）
     * @return 流程实例编号
     */
    String startFlow(TicketDO ticket);

}
