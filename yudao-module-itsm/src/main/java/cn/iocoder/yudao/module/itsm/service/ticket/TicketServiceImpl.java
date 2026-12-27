package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.bpm.controller.admin.task.vo.task.BpmTaskApproveReqVO;
import cn.iocoder.yudao.module.bpm.controller.admin.task.vo.task.BpmTaskRejectReqVO;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.enums.BpmnVariableConstants;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateService;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.SlaStatusEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.framework.datapermission.ItsmTicketDataPermissionRule;
import cn.iocoder.yudao.module.itsm.mq.TicketEvent;
import cn.iocoder.yudao.module.itsm.mq.TicketEventPublisher;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.flowable.task.api.Task;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_ASSIGNEE_INVALID;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_FLOW_NOT_STARTED;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_FLOW_TASK_NOT_EXISTS;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_ASSIGNEE;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_EXISTS;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NO_EXCEED;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_STATUS_CHANGED;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_STATUS_INVALID;

/**
 * ITSM 工单 Service 实现类
 */
@Service
@Validated
@Slf4j
public class TicketServiceImpl implements TicketService {

    /**
     * 工单号前缀格式：T + yyyyMMdd
     */
    private static final DateTimeFormatter TICKET_NO_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");
    /**
     * 工单号序号位数
     */
    private static final int TICKET_NO_SEQ_LENGTH = 4;
    /**
     * 工单号序号上限（4 位数字）
     */
    private static final int TICKET_NO_SEQ_MAX = 9999;
    /**
     * 工单号并发冲突时的最大插入尝试次数（含首次）
     */
    static final int TICKET_NO_INSERT_MAX_ATTEMPTS = 3;
    /**
     * SLA 状态：正常
     */
    private static final Integer SLA_STATUS_NORMAL = SlaStatusEnum.NORMAL.getStatus();

    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private TicketFlowService ticketFlowService;

    @Resource
    private BpmTaskQueryService bpmTaskQueryService;

    @Resource
    private BpmTaskUpdateService bpmTaskUpdateService;

    @Resource
    private BpmProcessInstanceUpdateService bpmProcessInstanceUpdateService;

    @Resource
    private AdminUserApi adminUserApi;

    @Resource
    private SlaService slaService;

    /**
     * 工单详情缓存 Service（设计文档 §6.8.1）
     *
     * 用 ObjectProvider 软依赖：本模块的单测切片（@Import(TicketServiceImpl.class)）不装 Redis / 缓存 Bean，
     * 没有缓存服务时直接查 DB（写操作也只是跳过 evict），不影响既有测试。
     */
    @Resource
    private ObjectProvider<TicketCacheService> ticketCacheServiceProvider;

    /**
     * 深分页阈值：offset 超过该值走延迟关联 SQL（设计文档 §6.8.2）
     *
     * 默认 1000（约 pageNo * pageSize 超过 1000 行），可用配置项 {@code yudao.itsm.ticket.deep-page-offset-threshold} 覆盖。
     */
    public static final long DEFAULT_DEEP_PAGE_OFFSET_THRESHOLD = 1000L;

    @Value("${yudao.itsm.ticket.deep-page-offset-threshold:1000}")
    private long deepPageOffsetThreshold = DEFAULT_DEEP_PAGE_OFFSET_THRESHOLD;

    /**
     * 工单事件发布器（设计文档 §6.6：local / redis / rabbitmq 三选一）
     *
     * 用 ObjectProvider 软依赖：本模块的单测切片（@Import(TicketServiceImpl.class)）不装 MQ 基础设施，
     * 没有发布器时只是不发事件（通知 / 索引是旁路），不影响工单写入。
     */
    @Resource
    private ObjectProvider<TicketEventPublisher> ticketEventPublisherProvider;

    /**
     * 工单数据权限规则（设计文档 §6.7）
     *
     * 用 ObjectProvider 软依赖：本模块的单测切片（@Import(TicketServiceImpl.class)）不装数据权限规则，
     * 没有规则时 getTicket 不做「非 SQL 路径」的可见性校验（SQL 路径仍由基座拦截器过滤）。
     */
    @Resource
    private ObjectProvider<ItsmTicketDataPermissionRule> dataPermissionRuleProvider;

    @Override
    // 隔离级别降为 READ_COMMITTED：generateTicketNo 是「先读最大号再插」的乐观做法，
    // 撞 uk_ticket_no 后要重新取号重试；而 MySQL InnoDB 默认的 REPEATABLE_READ 下，
    // 事务的读视图在第一次一致性读时确定，重试时的普通 SELECT 仍看不到并发事务刚提交的工单号，
    // 会重复生成同一个号、白白消耗掉重试次数。READ_COMMITTED 让每条语句取新快照，重试才真正有效。
    // 本方法内没有「同一行读两次必须一致」的依赖，降级是安全的。
    // 注意：本方法要求作为事务的最外层调用（目前唯一的调用方是 Controller）；若被嵌套进另一个隔离级别不同的事务，
    // Spring 会抛 IllegalTransactionStateException（参与已有事务时不允许声明不同的隔离级别）。
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    @DataPermission(enable = false) // 建单是写入流程：生成工单号需跨可见范围取最大号；启动流程触发的状态投影也不应按操作人数据范围过滤
    public Long createTicket(Long reporterId, Long reporterDeptId, TicketCreateReqVO createReqVO) {
        // 1. 插入工单
        TicketDO ticket = BeanUtils.toBean(createReqVO, TicketDO.class);
        // 创建时忽略 assigneeId：Flowable 的 handle 节点是「审批人自选」(candidateStrategy=34)，
        // 只有 assign 时通过 nextAssignees 才会分给处理人。若创建时把 assigneeId 落库，会出现
        // 「状态 1 已分配 + 工单表有处理人，但 handle 任务无处理人」的半坏状态（接单能过、处理完不成）。
        // 处理人必须通过 POST /itsm/ticket/assign 分派，字段保留仅为向后兼容。
        ticket.setAssigneeId(null);
        LocalDateTime createTime = LocalDateTime.now();
        ticket.setCreateTime(createTime);
        ticket.setStatus(TicketStatusEnum.NEW.getStatus());
        ticket.setReporterId(reporterId);
        ticket.setReporterDeptId(reporterDeptId);
        ticket.setSlaStatus(SLA_STATUS_NORMAL);
        // SLA 截止时间：按 (分类 + 优先级) 匹配 SLA 规则，sla_due_time = 建单时间 + duration_minutes；
        // 没有匹配规则（或规则时限非法）时保持 null，表示这张工单没有 SLA，扫描不会处理它（设计文档 §6.4）
        ticket.setSlaDueTime(slaService.calculateSlaDueTime(ticket.getCategoryId(), ticket.getPriority(), createTime));
        insertTicketWithTicketNoRetry(ticket);
        // 2. 启动 Flowable 流程实例，回写 processInstanceId（同一事务：发起失败则整单回滚）
        //    注意：启动时会同步触发 assign 节点的 TASK_CREATED，此时 processInstanceId 还没回写，
        //    TicketFlowListener 用流程实例的 businessKey（= 工单编号）兜底查工单并投影为「已分配」。
        String processInstanceId = ticketFlowService.startFlow(ticket);
        ticketMapper.updateById(new TicketDO().setId(ticket.getId()).setProcessInstanceId(processInstanceId));
        // 2.1 写时失效：建单后清掉可能的空值标记（此前无人查过，这里防御性清一次，避免极端情况下 30s 内读不到）
        evictTicketCache(ticket.getId());
        // 3. 发布「工单已创建」事件（事务提交后发送：监听器重新读库拿最新数据；索引 upsert / 兜底同步）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_CREATED, ticket, null);
        return ticket.getId();
    }

    @Override
    @DataPermission // 工单列表按「三级可见范围」过滤（设计文档 §6.7）；延迟关联 / 普通分页都经过 MyBatis 拦截器
    public PageResult<TicketDO> getTicketPage(TicketPageReqVO pageReqVO) {
        // 深分页（设计文档 §6.8.2）：offset 超过阈值走延迟关联 SQL（JOIN (SELECT id ... LIMIT ?, ?)）。
        // 延迟关联只支持 status / priority 两个过滤条件（走 idx_status_priority），
        // 带关键词 / 创建时间范围时退回普通分页（这些条件需要模糊/范围过滤，延迟关联收益不大且复杂）。
        if (isDeepPage(pageReqVO) && StrUtil.isBlank(pageReqVO.getKeyword())
                && pageReqVO.getCreateTime() == null) {
            return getTicketPageByDeferredJoin(pageReqVO);
        }
        return ticketMapper.selectPage(pageReqVO, new LambdaQueryWrapperX<TicketDO>()
                .eqIfPresent(TicketDO::getStatus, pageReqVO.getStatus())
                .eqIfPresent(TicketDO::getPriority, pageReqVO.getPriority())
                // 关键词：标题 OR 内容，模糊匹配
                .and(StrUtil.isNotBlank(pageReqVO.getKeyword()), wrapper -> wrapper
                        .like(TicketDO::getTitle, pageReqVO.getKeyword())
                        .or()
                        .like(TicketDO::getContent, pageReqVO.getKeyword()))
                .betweenIfPresent(TicketDO::getCreateTime, pageReqVO.getCreateTime())
                .orderByDesc(TicketDO::getId));
    }

    /**
     * 是否深分页（offset 超过阈值）
     *
     * @param pageReqVO 分页查询
     * @return 是否走延迟关联
     */
    private boolean isDeepPage(TicketPageReqVO pageReqVO) {
        if (pageReqVO.getPageNo() == null || pageReqVO.getPageSize() == null) {
            return false;
        }
        long offset = (long) (pageReqVO.getPageNo() - 1) * pageReqVO.getPageSize();
        return offset > deepPageOffsetThreshold;
    }

    /**
     * 深分页：延迟关联 SQL（先取 id 再回表，设计文档 §6.8.2）
     *
     * @param pageReqVO 分页查询（仅 status / priority 过滤）
     * @return 工单分页
     */
    private PageResult<TicketDO> getTicketPageByDeferredJoin(TicketPageReqVO pageReqVO) {
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        long offset = (long) (pageReqVO.getPageNo() - 1) * pageReqVO.getPageSize();
        List<TicketDO> list = ticketMapper.selectPageByDeferredJoin(tenantId, pageReqVO.getStatus(),
                pageReqVO.getPriority(), offset, pageReqVO.getPageSize());
        long total = ticketMapper.selectCountByDeferredJoin(tenantId, pageReqVO.getStatus(), pageReqVO.getPriority());
        return new PageResult<>(list, total);
    }

    @Override
    @DataPermission(enable = false)
    public TicketDO getTicket(Long id) {
        TicketDO ticket = loadTicket(id);
        // 数据权限（设计文档 §6.7）：详情走缓存 / 不带数据权限的 SQL（见 TicketCacheService），
        // 这里在 Java 侧按与 SQL 条件同一口径做可见性校验——不可见按「不存在」返回 null（不泄露工单是否存在）
        if (ticket == null) {
            return null;
        }
        ItsmTicketDataPermissionRule rule = getDataPermissionRule();
        if (rule != null && !rule.isVisible(ticket)) {
            return null;
        }
        return ticket;
    }

    /**
     * 加载工单（缓存优先，回源 DB）——不包含数据权限校验
     *
     * @param id 工单编号
     * @return 工单；不存在返回 null
     */
    private TicketDO loadTicket(Long id) {
        TicketCacheService cacheService = getTicketCacheService();
        if (cacheService == null) {
            return ticketMapper.selectById(id);
        }
        return cacheService.get(id);
    }

    /**
     * 取数据权限规则（软依赖）
     *
     * @return 规则；未装配返回 null
     */
    private ItsmTicketDataPermissionRule getDataPermissionRule() {
        return dataPermissionRuleProvider != null ? dataPermissionRuleProvider.getIfAvailable() : null;
    }

    /**
     * 写时失效：工单行变更后删除详情缓存（设计文档 §6.8.1）
     *
     * 缓存服务是软依赖：单测切片没有缓存 Bean 时跳过。
     *
     * @param id 工单编号
     */
    private void evictTicketCache(Long id) {
        TicketCacheService cacheService = getTicketCacheService();
        if (cacheService == null) {
            return;
        }
        try {
            cacheService.evict(id);
        } catch (Exception ex) {
            // 缓存是旁路：删除失败只记日志，不能回滚已经完成的工单状态变更（TTL 5min 兜底）
            log.warn("[evictTicketCache][工单({}) 删除详情缓存失败：{}]", id, ex.getMessage());
        }
    }

    /**
     * 取工单详情缓存 Service（软依赖）
     *
     * @return 缓存 Service；未装配返回 null
     */
    private TicketCacheService getTicketCacheService() {
        return ticketCacheServiceProvider != null ? ticketCacheServiceProvider.getIfAvailable() : null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataPermission(enable = false)
    public void updateTicketStatus(Long id, TicketStatusEnum from, TicketStatusEnum to) {
        // 1. 校验参数
        if (from == to) {
            throw exception(TICKET_STATUS_INVALID);
        }
        // 2. 校验工单存在（CAS 更新影响 0 行时，需要区分「不存在」和「状态已变更」）
        if (ticketMapper.selectById(id) == null) {
            throw exception(TICKET_NOT_EXISTS);
        }
        // 3. CAS 条件更新：只有当前状态等于 from 时才更新为 to，防止并发改乱状态
        //    注意：这是「并发控制」，不是「幂等」——幂等由 Controller 的 @Idempotent 负责
        int updateCount = ticketMapper.updateStatus(id, from.getStatus(), to.getStatus());
        if (updateCount == 0) {
            throw exception(TICKET_STATUS_CHANGED);
        }
        // 3.1 写时失效：工单状态变更后删除详情缓存（设计文档 §6.8.1）
        evictTicketCache(id);
        // 4. 发布「工单已更新」事件（同步搜索索引；无通知）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_UPDATED, id, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataPermission(enable = false)
    public void acceptTicket(Long ticketId, Long userId) {
        // 1. 校验工单存在（CAS 影响 0 行时，需要区分「不存在」和「状态不是已分配」）
        TicketDO ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw exception(TICKET_NOT_EXISTS);
        }
        // 2. 校验接单人：已分派处理人时，只有被分派的处理人可以接单。
        //    历史工单（assignee_id 为空）不校验，避免分派功能上线前创建的工单无法接单。
        if (ticket.getAssigneeId() != null && !Objects.equals(ticket.getAssigneeId(), userId)) {
            throw exception(TICKET_NOT_ASSIGNEE);
        }
        // 3. CAS 条件更新：只有当前状态是「已分配」时才更新为「处理中」，并写入接单时间
        //    重复接单 / 并发接单时只有一次能成功，其余抛 TICKET_STATUS_CHANGED（设计文档 §6.3/§6.8.3）
        //    注意：userId 除了上面的身份校验外不落库（审计字段按登录用户自动填充）
        log.debug("[acceptTicket][工单({}) 由用户({}) 接单]", ticketId, userId);
        LocalDateTime acceptedTime = LocalDateTime.now();
        int updateCount = ticketMapper.accept(ticketId, acceptedTime);
        if (updateCount == 0) {
            throw exception(TICKET_STATUS_CHANGED);
        }
        // 3.1 写时失效：接单（1 → 2）后删除详情缓存（设计文档 §6.8.1）
        evictTicketCache(ticketId);
        // 4. 发布「工单已更新」事件（接单 1 → 2，同步搜索索引）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_UPDATED, ticketId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataPermission(enable = false)
    public void assignTicket(Long ticketId, Long assigneeUserId, Long operatorUserId) {
        // 1. 校验工单与流程实例
        TicketDO ticket = validateTicketWithFlow(ticketId);
        // 2. 校验处理人：必须存在且启用，否则流程会分给一个不可用的处理人
        AdminUserRespDTO assignee = adminUserApi.getUser(assigneeUserId);
        if (assignee == null || CommonStatusEnum.isDisable(assignee.getStatus())) {
            throw exception(TICKET_ASSIGNEE_INVALID);
        }
        // 3. 找到「分派」节点的待办任务（重复分派 / 已进入处理节点时找不到）
        Task assignTask = getRunningTask(ticket, TicketFlowService.TASK_DEFINE_KEY_ASSIGN, "分派");
        // 4. 覆盖「处理」节点的审批人自选变量：基座 validateAndSetNextAssignees 在变量已存在时
        //    「不允许覆盖」（例如处理人退回分派节点后重新分派给别人，变量里还留着旧处理人），
        //    所以这里先写成本次选定的处理人，保证重新分派真的生效
        overrideHandleAssignees(ticket, assigneeUserId);
        // 5. 审批通过分派任务 + 指定处理节点审批人（handle 节点 candidateStrategy=34 审批人自选，必须传）
        bpmTaskUpdateService.approveTask(operatorUserId, new BpmTaskApproveReqVO()
                .setId(assignTask.getId())
                .setReason(StrUtil.format("分派给用户({})", assigneeUserId))
                .setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(assigneeUserId))));
        // 6. 写回工单处理人（Task 4 留下的「assignee_id 没有写入方」在这里补齐），并清空上一次的接单时间
        ticketMapper.assign(ticketId, assigneeUserId);
        // 6.1 写时失效：分派后删除详情缓存（设计文档 §6.8.1）
        evictTicketCache(ticketId);
        // 7. 发布「工单已分派」事件（通知处理人 itsm_ticket_assigned + 同步搜索索引）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_ASSIGNED, ticket, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataPermission(enable = false)
    public void completeTicket(Long ticketId, Long operatorUserId) {
        // 1. 校验工单与流程实例
        TicketDO ticket = validateTicketWithFlow(ticketId);
        // 2. 找到「处理」节点的待办任务
        Task handleTask = getRunningTask(ticket, TicketFlowService.TASK_DEFINE_KEY_HANDLE, "处理");
        // 3. 审批通过处理任务 → 验收节点任务创建（监听器投影为 3 待验收）
        bpmTaskUpdateService.approveTask(operatorUserId, new BpmTaskApproveReqVO()
                .setId(handleTask.getId()).setReason("处理完成"));
        // 4. 写解决时间（SLA 按解决停表）：要求此刻工单已被投影为 3 待验收，见 TicketMapper#resolve
        int resolveCount = ticketMapper.resolve(ticketId, LocalDateTime.now());
        if (resolveCount == 0) {
            // 状态投影是监听器同步完成的，理论上不会走到这里；记录日志便于排查乱序，不影响流程
            log.warn("[completeTicket][工单({}) 状态未投影为待验收，跳过写解决时间]", ticketId);
        }
        // 4.1 写时失效：处理完成后删除详情缓存（设计文档 §6.8.1）
        evictTicketCache(ticketId);
        // 5. 发布「工单已更新」事件（3 待验收 + 解决时间，同步搜索索引）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_UPDATED, ticketId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataPermission(enable = false)
    public void approveAcceptance(Long ticketId, Long operatorUserId) {
        // 1. 校验工单与流程实例
        TicketDO ticket = validateTicketWithFlow(ticketId);
        // 2. 找到「验收」节点的待办任务
        Task acceptTask = getRunningTask(ticket, TicketFlowService.TASK_DEFINE_KEY_ACCEPT, "验收");
        // 3. 审批通过验收任务：显式写 PROCESS_OUTCOME=APPROVED（而不是省略走默认分支）——
        //    万一流转变量里残留了 OUTCOME_REJECTED（例如历史版本用网关驳回、或人工改过变量），
        //    省略不传会让网关一直回到处理人；显式覆盖才能保证「验收通过」一定结束流程。
        //    → BpmProcessInstanceStatusEvent(APPROVE) → 监听器把工单置为 4 已关闭 + 关闭时间
        bpmTaskUpdateService.approveTask(operatorUserId, new BpmTaskApproveReqVO()
                .setId(acceptTask.getId()).setReason("验收通过")
                .setVariables(Map.of(TicketFlowService.VARIABLE_OUTCOME, TicketFlowService.OUTCOME_APPROVED)));
        // 3.1 写时失效：验收通过（流程结束 → 监听器把工单置为 4 已关闭）后删除详情缓存
        //      （用 evict 而不是 update：删除会在事务提交后执行，监听器对关闭状态的写也在同一事务里）
        evictTicketCache(ticketId);
        // 4. 发布「工单已更新」事件（4 已关闭，同步搜索索引）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_UPDATED, ticketId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataPermission(enable = false)
    public void rejectAcceptance(Long ticketId, Long operatorUserId, String reason) {
        // 1. 校验工单与流程实例
        TicketDO ticket = validateTicketWithFlow(ticketId);
        // 2. 找到「验收」节点的待办任务
        Task acceptTask = getRunningTask(ticket, TicketFlowService.TASK_DEFINE_KEY_ACCEPT, "验收");
        // 3. 驳回：基座按 BPMN 的 rejectReturnTaskId=handle 退回处理人（新建 handle 任务）
        //    → 监听器把工单从 3 待验收 拉回 2 处理中
        bpmTaskUpdateService.rejectTask(operatorUserId, new BpmTaskRejectReqVO()
                .setId(acceptTask.getId()).setReason(reason));
        // 4. 清空解决时间，SLA 恢复计时（设计文档 §6.4：驳回回到处理中时继续计时）
        ticketMapper.clearResolvedTime(ticketId);
        // 4.1 写时失效：验收驳回后删除详情缓存（设计文档 §6.8.1）
        evictTicketCache(ticketId);
        // 5. 发布「工单已退回」事件（通知处理人 itsm_ticket_rejected + 同步搜索索引）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_REJECTED, ticket, reason);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @DataPermission(enable = false)
    public void rejectAssignment(Long ticketId, Long operatorUserId, String reason) {
        // 1. 校验工单与流程实例
        TicketDO ticket = validateTicketWithFlow(ticketId);
        // 2. 找到「处理」节点的待办任务
        Task handleTask = getRunningTask(ticket, TicketFlowService.TASK_DEFINE_KEY_HANDLE, "处理");
        // 3. 驳回：基座按 BPMN 的 rejectReturnTaskId=assign 退回分派节点（新建 assign 任务）
        //    → 监听器把工单投影为 1 已分配
        bpmTaskUpdateService.rejectTask(operatorUserId, new BpmTaskRejectReqVO()
                .setId(handleTask.getId()).setReason(reason));
        // 4. 清空处理人与接单时间：回到「已分配」等重新分派，避免把旧处理人当成当前处理人
        ticketMapper.clearAssignee(ticketId);
        // 4.1 写时失效：处理人退回后删除详情缓存（设计文档 §6.8.1）
        evictTicketCache(ticketId);
        // 5. 发布「工单已退回」事件（assignee 已清空 → 通知提交人 itsm_ticket_rejected + 同步搜索索引）
        publishEventAfterCommit(TicketEventTypeEnum.TICKET_REJECTED, ticket, reason);
    }

    // ========== 流程任务相关的工具方法 ==========

    /**
     * 发布工单事件（事务提交后发送，失败只记录日志，不影响业务）
     *
     * @param type     事件类型
     * @param ticket   工单（提供 ticketId + tenantId）
     * @param reason   退回原因（可空）
     */
    private void publishEventAfterCommit(TicketEventTypeEnum type, TicketDO ticket, String reason) {
        TicketEventPublisher publisher = ticketEventPublisherProvider != null
                ? ticketEventPublisherProvider.getIfAvailable() : null;
        if (publisher == null) {
            return;
        }
        try {
            publisher.publishAfterCommit(TicketEvent.of(type, ticket, reason));
        } catch (Exception ex) {
            // 事件是旁路：发布失败只记日志，不能回滚已经完成的工单状态变更
            log.error("[publishEventAfterCommit][工单({}) 事件({}) 发布失败]", ticket.getId(), type.getType(), ex);
        }
    }

    /**
     * 发布工单事件（只有工单编号时使用：事件消费者按 ticketId 重新读库）
     *
     * @param type     事件类型
     * @param ticketId 工单编号
     * @param reason   退回原因（可空）
     */
    private void publishEventAfterCommit(TicketEventTypeEnum type, Long ticketId, String reason) {
        TicketDO ticket = new TicketDO();
        ticket.setId(ticketId);
        ticket.setTenantId(TenantContextHolder.getTenantId());
        publishEventAfterCommit(type, ticket, reason);
    }

    /**
     * 覆盖「处理」节点的审批人自选变量
     *
     * 基座 {@code BpmTaskUpdateServiceImpl#validateAndSetNextAssignees} 的逻辑是「如果当前节点已经存在审批人，
     * 则不允许覆盖」（场景：并行节点后再次进入审批人自选节点，避免把已选的人冲掉）。但对工单场景，
     * 「处理人退回 → 重新分派」时旧处理人还留在变量里，不覆盖就会把工单再分给旧处理人——所以这里主动覆盖。
     *
     * 变量名与结构复用基座的 {@code BpmnVariableConstants#PROCESS_INSTANCE_VARIABLE_APPROVE_USER_SELECT_ASSIGNEES}
     * （{@code Map<taskDefinitionKey, List<userId>>}），不引基座常量以外的东西。
     *
     * @param ticket         工单
     * @param assigneeUserId 本次选定的处理人
     */
    private void overrideHandleAssignees(TicketDO ticket, Long assigneeUserId) {
        Map<String, List<Long>> approveUserSelectAssignees = new HashMap<>();
        approveUserSelectAssignees.put(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(assigneeUserId));
        bpmProcessInstanceUpdateService.updateProcessInstanceVariables(ticket.getProcessInstanceId(),
                Map.of(BpmnVariableConstants.PROCESS_INSTANCE_VARIABLE_APPROVE_USER_SELECT_ASSIGNEES,
                        approveUserSelectAssignees));
    }

    /**
     * 校验工单存在且已启动流程
     *
     * @param ticketId 工单编号
     * @return 工单
     */
    private TicketDO validateTicketWithFlow(Long ticketId) {
        TicketDO ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw exception(TICKET_NOT_EXISTS);
        }
        if (StrUtil.isEmpty(ticket.getProcessInstanceId())) {
            throw exception(TICKET_FLOW_NOT_STARTED);
        }
        return ticket;
    }

    /**
     * 查询工单流程实例下指定节点的待办任务
     *
     * 一个工单只有一个流程实例，且各节点是串行的，正常情况下最多 1 条运行中的任务；
     * 取第 1 条避免脏数据（多实例、重复部署后残留）导致异常。
     *
     * @param ticket          工单
     * @param taskDefineKey   任务节点标识
     * @param taskDefineName  任务节点名称（错误提示用）
     * @return 待办任务
     */
    private Task getRunningTask(TicketDO ticket, String taskDefineKey, String taskDefineName) {
        List<Task> tasks = bpmTaskQueryService.getRunningTaskListByProcessInstanceId(
                ticket.getProcessInstanceId(), null, taskDefineKey);
        if (CollUtil.isEmpty(tasks)) {
            throw exception(TICKET_FLOW_TASK_NOT_EXISTS, taskDefineName);
        }
        return tasks.get(0);
    }

    /**
     * 插入工单：ticketNo 并发冲突（uk_ticket_no）时重新生成并重试，最多 {@link #TICKET_NO_INSERT_MAX_ATTEMPTS} 次
     *
     * <p>为什么可以捕获 {@link DuplicateKeyException} 后在同一个事务里重试：
     * <ul>
     *     <li>并发窗口：两个请求各自读到同一个最大号（或跨租户各自读到相同前缀）→ 生成相同 ticketNo；</li>
     *     <li>第一个插入成功但未提交，第二个插入在唯一索引上等待行锁；第一个提交后第二个收到唯一键冲突
     *         （MySQL 1062 / H2 23505，Spring 统一翻译为 {@link DuplicateKeyException}）。</li>
     *     <li>唯一键冲突只回滚当前语句，不中止事务；异常在方法内部被捕获，不会穿过 {@code @Transactional}
     *         代理，因此事务不会被标记 rollback-only。</li>
     * </ul>
     *
     * <p><b>重试能拿到更大的号，依赖 {@link #createTicket} 的 {@code isolation = READ_COMMITTED}</b>：
     * MySQL InnoDB 默认 REPEATABLE_READ 会在事务内第一次一致性读时固定读视图，冲突行在快照之后才提交，
     * 重试时的普通 SELECT 看不到它 → 重复生成同一个号 → 空耗重试次数。READ_COMMITTED 每条语句取新快照，
     * 才能读到冲突行并 +1。若把 {@code createTicket} 的隔离级别改回默认，本重试在真实并发下不再生效
     * （行为退化为「照旧抛冲突异常」），此时应改为 {@code SELECT ... FOR UPDATE} 加锁取号或 Redis INCR。
     *
     * <p>流程启动（{@link TicketFlowService#startFlow}）在插入成功之后才执行，因此重试不会重复启动流程。
     *
     * @param ticket 已填好全部字段、尚不含 ticketNo 的工单（成功后被写入 id）
     */
    private void insertTicketWithTicketNoRetry(TicketDO ticket) {
        for (int attempt = 1; ; attempt++) {
            ticket.setTicketNo(generateTicketNo());
            try {
                ticketMapper.insert(ticket);
                return;
            } catch (DuplicateKeyException ex) {
                if (attempt >= TICKET_NO_INSERT_MAX_ATTEMPTS) {
                    log.error("[insertTicketWithTicketNoRetry][工单号({}) 连续 {} 次冲突，放弃]",
                            ticket.getTicketNo(), attempt, ex);
                    throw ex;
                }
                log.warn("[insertTicketWithTicketNoRetry][工单号({}) 冲突（第 {} 次尝试），重新生成后重试：{}]",
                        ticket.getTicketNo(), attempt, ex.getMessage());
                // MyBatis-Plus insert 会把自增/雪花 id 回填到实体上；冲突时没有真正插入，清掉避免重试带脏 id
                ticket.setId(null);
            }
        }
    }

    /**
     * 生成工单号：T{yyyyMMdd}{4 位序号}
     *
     * 实现说明：取当日已有工单号的最大值 + 1（不依赖 Redis）。
     * 1. 查询时忽略租户：uk_ticket_no 是「工单号」单列唯一索引（设计 §5.1），跨租户也不能重号；
     * 2. 并发创建可能生成相同工单号：由 {@link #insertTicketWithTicketNoRetry} 捕获
     *    {@code DuplicateKeyException} 后重新取最大号 + 1 重试，最多 3 次，仍冲突才抛错让事务回滚
     *    （不会重号，也不会静默丢单）。重试能读到并发事务刚提交的号，前提是调用方事务为
     *    READ_COMMITTED（见 {@code createTicket} 上的隔离级别说明）；
     * 3. 号段用尽（当日超过 9999 单）抛 {@link cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants#TICKET_NO_EXCEED}。
     */
    private String generateTicketNo() {
        String prefix = "T" + LocalDate.now().format(TICKET_NO_DATE_FORMATTER);
        List<TicketDO> lastTickets = TenantUtils.executeIgnore(() -> ticketMapper.selectListLimitN(
                new LambdaQueryWrapperX<TicketDO>()
                        .likeRight(TicketDO::getTicketNo, prefix)
                        .orderByDesc(TicketDO::getTicketNo), 1));
        int seq = 1;
        TicketDO lastTicket = CollUtil.getFirst(lastTickets);
        if (lastTicket != null) {
            String lastSeq = StrUtil.subSuf(lastTicket.getTicketNo(), prefix.length());
            // 前缀相同但后缀不是纯数字时（脏数据），按 1 重新开始，避免 NumberFormatException
            if (StrUtil.isNumeric(lastSeq)) {
                seq = Integer.parseInt(lastSeq) + 1;
            }
        }
        if (seq > TICKET_NO_SEQ_MAX) {
            throw exception(TICKET_NO_EXCEED, prefix);
        }
        return prefix + StrUtil.padPre(String.valueOf(seq), TICKET_NO_SEQ_LENGTH, '0');
    }

}
