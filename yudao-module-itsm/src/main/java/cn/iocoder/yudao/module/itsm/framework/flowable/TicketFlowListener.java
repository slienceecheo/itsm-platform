package cn.iocoder.yudao.module.itsm.framework.flowable;

import cn.iocoder.yudao.framework.common.util.number.NumberUtils;
import cn.iocoder.yudao.framework.datapermission.core.util.DataPermissionUtils;
import cn.iocoder.yudao.module.bpm.api.event.BpmProcessInstanceStatusEvent;
import cn.iocoder.yudao.module.bpm.api.event.BpmProcessInstanceStatusEventListener;
import cn.iocoder.yudao.module.bpm.enums.task.BpmProcessInstanceStatusEnum;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.util.FlowableUtils;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.mq.TicketEvent;
import cn.iocoder.yudao.module.itsm.mq.TicketEventPublisher;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketFlowService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEntityEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEventListener;
import org.flowable.common.engine.api.delegate.event.FlowableEventType;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Objects;
import java.util.Set;

/**
 * 工单状态投影监听器
 *
 * 设计：Flowable 是唯一的流程状态权威，工单表的 {@code status} 只是投影（设计文档 §6.1 / §6.3）。
 * 本类同时挂在两条事件通道上：
 * 1. 实现 {@link FlowableEventListener}，被基座 {@code BpmFlowableConfiguration} 通过
 *    {@code ObjectProvider<FlowableEventListener>} 自动注册到 Flowable 事件总线 —— 监听 {@code TASK_CREATED}，
 *    按 {@code taskDefinitionKey} 投影「分派 → 1 已分配」「验收 → 3 待验收」，
 *    以及「验收驳回回到处理节点 → 2 处理中」；
 * 2. 继承 {@link BpmProcessInstanceStatusEventListener}，监听流程实例结果事件 ——
 *    验收通过（流程结束，状态 APPROVE）→「4 已关闭」。
 *    这里不直接监听 Flowable 的 {@code PROCESS_COMPLETED}，因为它无法区分「验收通过」和「驳回到结束」，
 *    而 {@link BpmProcessInstanceStatusEvent} 携带了基座计算好的流程实例状态。
 *
 * 「接单」（1 → 2）不是 Flowable 事件，是工单自己的动作，见 {@code TicketService#acceptTicket}。
 *
 * 幂等：Flowable 可能重放事件，所有更新都是条件更新（{@code UPDATE ... WHERE status <> ?}），
 * 重复执行影响 0 行（设计文档 §6.3）。已关闭是终态，迟到的任务事件不会把工单拉回去。
 *
 * @see <a href="docs/superpowers/specs/2026-12-26-itsm-design.md">设计文档 §6.3 状态投影</a>
 */
@Component
@Slf4j
public class TicketFlowListener extends BpmProcessInstanceStatusEventListener implements FlowableEventListener {

    /**
     * 本监听器关心的 Flowable 事件：只需要任务创建；流程结束走 {@link BpmProcessInstanceStatusEvent}
     */
    private static final Set<FlowableEngineEventType> TYPES = Set.of(FlowableEngineEventType.TASK_CREATED);

    @Resource
    private TicketMapper ticketMapper;

    /**
     * 延迟注入：本 Bean 参与 Flowable 引擎的构建（被 BpmFlowableConfiguration 收集为事件监听器），
     * 直接注入引擎的 RuntimeService 会造成循环依赖
     */
    @Resource
    @Lazy
    private RuntimeService runtimeService;

    /**
     * 工单事件发布器（可选）：投影出状态后发「工单已更新」事件，让搜索索引跟上 Flowable 驱动的那几次
     * 状态变化（分派 / 待验收 / 驳回回到处理中 / 关闭）。用 ObjectProvider 是因为本监听器会被 Flowable
     * 引擎构建时收集，不能强依赖 MQ 基础设施；发布失败只记日志（旁路）。
     */
    @Resource
    private ObjectProvider<TicketEventPublisher> ticketEventPublisherProvider;

    /**
     * 工单详情缓存（可选，软依赖）：状态投影后写时失效（设计文档 §6.8.1）
     *
     * 用 ObjectProvider 是因为本监听器会被 Flowable 引擎构建时收集，不能强依赖缓存 / Redis 基础设施；
     * 没有缓存服务时跳过。
     */
    @Resource
    private ObjectProvider<cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService> ticketCacheServiceProvider;

    // ========== Flowable 事件（TASK_CREATED） ==========

    @Override
    public void onEvent(FlowableEvent event) {
        if (event == null || event.getType() != FlowableEngineEventType.TASK_CREATED) {
            return;
        }
        if (!(event instanceof FlowableEngineEntityEvent entityEvent)
                || !(entityEvent.getEntity() instanceof Task task)) {
            return;
        }
        // 不是本流程的节点，直接跳过（避免无谓查库）
        if (!isProjectionNode(task.getTaskDefinitionKey())) {
            return;
        }
        // 在流程实例所属租户下投影（事件可能在异步线程触发，租户上下文不可依赖）；
        // 同时忽略数据权限：状态投影是系统事件，不能因为「当前登录用户」的可见范围而漏改工单
        // （用基座 DataPermissionUtils 显式压栈，不依赖 AOP：本类的 onEvent(BpmProcessInstanceStatusEvent)
        //  被父类 final onApplicationEvent 自调用，注解式拦截对它无效）
        DataPermissionUtils.executeIgnore(() -> FlowableUtils.execute(task.getTenantId(),
                () -> projectStatus(task.getProcessInstanceId(), task.getTaskDefinitionKey())));
    }

    /**
     * 是否为投影节点
     *
     * @param taskDefinitionKey 任务节点标识
     * @return 是否
     */
    private static boolean isProjectionNode(String taskDefinitionKey) {
        return TicketFlowService.TASK_DEFINE_KEY_ASSIGN.equals(taskDefinitionKey)
                || TicketFlowService.TASK_DEFINE_KEY_ACCEPT.equals(taskDefinitionKey)
                || TicketFlowService.TASK_DEFINE_KEY_HANDLE.equals(taskDefinitionKey);
    }

    /**
     * 投影工单状态（幂等）
     *
     * 映射（设计文档 §6.3 / §6.4）：
     * 1. {@code TASK_CREATED(assign)} → 1 已分配（也包括处理人退回分派节点的情况）；
     * 2. {@code TASK_CREATED(accept)} → 3 待验收；
     * 3. {@code TASK_CREATED(handle)}：分派完成时保持 1 已分配（等处理人「接单」），
     *    但若当前是 3 待验收，说明是提交人验收驳回，回 2 处理中（SLA 恢复计时）。
     *
     * 所有更新都是条件更新，事件重放时影响 0 行。
     *
     * @param processInstanceId 流程实例编号
     * @param taskDefinitionKey 任务节点标识
     */
    private void projectStatus(String processInstanceId, String taskDefinitionKey) {
        TicketDO ticket = getTicket(processInstanceId);
        if (ticket == null) {
            // 流程实例与工单没有关联（如其它模块的流程），忽略即可
            return;
        }
        // 已关闭是终态：流程结束后的迟到事件不允许把工单拉回中间状态
        if (TicketStatusEnum.CLOSED.getStatus().equals(ticket.getStatus())) {
            log.warn("[projectStatus][工单({}) 已关闭，忽略节点({})的投影]", ticket.getId(), taskDefinitionKey);
            return;
        }
        int updateCount;
        if (TicketFlowService.TASK_DEFINE_KEY_ASSIGN.equals(taskDefinitionKey)) {
            updateCount = ticketMapper.updateStatusIfNotEqual(ticket.getId(), TicketStatusEnum.ASSIGNED.getStatus());
        } else if (TicketFlowService.TASK_DEFINE_KEY_ACCEPT.equals(taskDefinitionKey)) {
            updateCount = ticketMapper.updateStatusIfNotEqual(ticket.getId(), TicketStatusEnum.PENDING_ACCEPT.getStatus());
        } else {
            // handle：只有「验收驳回」（当前 3 待验收）才回 2 处理中；首次分派后保持 1 已分配，等接单
            updateCount = ticketMapper.updateStatus(ticket.getId(),
                    TicketStatusEnum.PENDING_ACCEPT.getStatus(), TicketStatusEnum.PROCESSING.getStatus());
        }
        if (updateCount == 0) {
            // 状态与目标一致，或不是该投影的前置状态（例如首次分派到处理节点），无需更新
            log.debug("[projectStatus][工单({}) 节点({}) 无需更新]", ticket.getId(), taskDefinitionKey);
            return;
        }
        // 写时失效：状态投影后删除工单详情缓存（设计文档 §6.8.1）
        evictTicketCache(ticket.getId());
        // 投影成功 → 发「工单已更新」事件（搜索索引跟随状态变化；不通知）
        publishUpdatedQuietly(ticket);
    }

    /**
     * 按流程实例编号查询工单
     *
     * 特殊：{@code createTicket} 的顺序是「插入工单 → 启动流程实例 → 回写 processInstanceId」，
     * 第一笔 {@code TASK_CREATED(assign)} 在回写之前触发，此时按 processInstanceId 查不到工单。
     * 用流程实例的 businessKey（= 工单编号）兜底；且只在流程定义 key 匹配时兜底，避免误伤其它模块的流程。
     *
     * @param processInstanceId 流程实例编号
     * @return 工单；无关联时返回 null
     */
    private TicketDO getTicket(String processInstanceId) {
        TicketDO ticket = ticketMapper.selectByProcessInstanceId(processInstanceId);
        if (ticket != null) {
            return ticket;
        }
        ProcessInstance instance = runtimeService.createProcessInstanceQuery()
                .processInstanceId(processInstanceId).singleResult();
        if (instance == null
                || !Objects.equals(TicketFlowService.PROCESS_DEFINITION_KEY, instance.getProcessDefinitionKey())) {
            return null;
        }
        Long ticketId = NumberUtils.parseLong(instance.getBusinessKey());
        return ticketId != null ? ticketMapper.selectById(ticketId) : null;
    }

    // ========== 流程实例结果事件（验收通过 → 已关闭） ==========

    @Override
    protected String getProcessDefinitionKey() {
        return TicketFlowService.PROCESS_DEFINITION_KEY;
    }

    @Override
    protected void onEvent(BpmProcessInstanceStatusEvent event) {
        // 忽略数据权限：流程结束是系统事件（且本方法由父类 final onApplicationEvent 自调用，注解式 AOP 无法拦截）
        DataPermissionUtils.executeIgnore(() -> doOnProcessInstanceStatusEvent(event));
    }

    /**
     * 处理流程实例结果事件（验收通过 → 已关闭）
     *
     * @param event 流程实例状态事件
     */
    private void doOnProcessInstanceStatusEvent(BpmProcessInstanceStatusEvent event) {
        // 只有「审批通过」（流程正常走到结束）才关闭工单；
        // 驳回 / 取消不在这里处理（驳回由 BPMN 退回到处理节点，流程仍在运行）
        if (!BpmProcessInstanceStatusEnum.APPROVE.getStatus().equals(event.getStatus())) {
            return;
        }
        TicketDO ticket = ticketMapper.selectByProcessInstanceId(event.getId());
        if (ticket == null) {
            log.warn("[onEvent][流程实例({}) 未找到关联工单]", event.getId());
            return;
        }
        // 关闭是条件更新：已关闭时影响 0 行，重复事件天然幂等
        int updateCount = ticketMapper.close(ticket.getId(), LocalDateTime.now());
        if (updateCount > 0) {
            // 写时失效：关闭后删除工单详情缓存（设计文档 §6.8.1）
            evictTicketCache(ticket.getId());
            publishUpdatedQuietly(ticket);
        }
    }

    /**
     * 写时失效：删除工单详情缓存（缓存服务是软依赖，没有则跳过；异常只记日志）
     *
     * @param ticketId 工单编号
     */
    private void evictTicketCache(Long ticketId) {
        if (ticketCacheServiceProvider == null) {
            return;
        }
        var cacheService = ticketCacheServiceProvider.getIfAvailable();
        if (cacheService == null) {
            return;
        }
        try {
            cacheService.evict(ticketId);
        } catch (Exception ex) {
            log.warn("[evictTicketCache][工单({}) 删除详情缓存失败：{}]", ticketId, ex.getMessage());
        }
    }

    /**
     * 发布「工单已更新」事件（搜索索引同步；失败只记日志）
     *
     * 注意：Flowable 事件可能发生在异步线程 / 事务提交前，这里用 {@link TicketEventPublisher#publishAfterCommit}
     * 延迟到提交后（无事务时立即发送），与 TicketServiceImpl 的事件语义一致。
     *
     * @param ticket 工单（提供 id + tenantId）
     */
    private void publishUpdatedQuietly(TicketDO ticket) {
        TicketEventPublisher publisher = ticketEventPublisherProvider != null
                ? ticketEventPublisherProvider.getIfAvailable() : null;
        if (publisher == null) {
            return;
        }
        try {
            publisher.publishAfterCommit(TicketEvent.of(TicketEventTypeEnum.TICKET_UPDATED, ticket, null));
        } catch (Exception ex) {
            log.error("[publishUpdatedQuietly][工单({}) 事件发布失败]", ticket.getId(), ex);
        }
    }

    // ========== FlowableEventListener 的其它约定 ==========

    @Override
    public Collection<? extends FlowableEventType> getTypes() {
        return TYPES;
    }

    /**
     * 投影失败不阻断业务流程：工单状态是从数据，不能因为它的异常让审批/发起失败
     */
    @Override
    public boolean isFailOnException() {
        return false;
    }

    @Override
    public boolean isFireOnTransactionLifecycleEvent() {
        return false;
    }

    @Override
    public String getOnTransaction() {
        return null;
    }

}
