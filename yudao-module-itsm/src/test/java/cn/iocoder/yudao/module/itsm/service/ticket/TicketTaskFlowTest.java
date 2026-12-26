package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.bpm.api.task.BpmProcessInstanceApiImpl;
import cn.iocoder.yudao.module.bpm.controller.admin.definition.vo.model.BpmModelSaveReqVO;
import cn.iocoder.yudao.module.bpm.dal.dataobject.definition.BpmCategoryDO;
import cn.iocoder.yudao.module.bpm.dal.dataobject.definition.BpmProcessDefinitionInfoDO;
import cn.iocoder.yudao.module.bpm.dal.mysql.definition.BpmProcessDefinitionInfoMapper;
import cn.iocoder.yudao.module.bpm.dal.redis.BpmProcessIdRedisDAO;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelFormTypeEnum;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelTypeEnum;
import cn.iocoder.yudao.module.bpm.framework.flowable.config.BpmFlowableConfiguration;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.candidate.BpmTaskCandidateInvoker;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.enums.BpmnVariableConstants;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.listener.BpmCallActivityListener;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.listener.BpmProcessInstanceEventListener;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.listener.BpmTaskEventListener;
import cn.iocoder.yudao.module.bpm.service.comment.BpmCommentService;
import cn.iocoder.yudao.module.bpm.service.definition.BpmCategoryService;
import cn.iocoder.yudao.module.bpm.service.definition.BpmFormService;
import cn.iocoder.yudao.module.bpm.service.definition.BpmModelService;
import cn.iocoder.yudao.module.bpm.service.definition.BpmModelServiceImpl;
import cn.iocoder.yudao.module.bpm.service.definition.BpmProcessDefinitionService;
import cn.iocoder.yudao.module.bpm.service.definition.BpmProcessDefinitionServiceImpl;
import cn.iocoder.yudao.module.bpm.service.message.BpmMessageService;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceCopyService;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceQueryServiceImpl;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateServiceImpl;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryServiceImpl;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateServiceImpl;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.itsm.framework.flowable.TicketFlowListener;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.annotation.Resource;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.flowable.engine.HistoryService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.spring.boot.ProcessEngineAutoConfiguration;
import org.flowable.spring.boot.ProcessEngineServicesAutoConfiguration;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertServiceException;
import static cn.iocoder.yudao.module.bpm.enums.ErrorCodeConstants.TASK_OPERATE_FAIL_ASSIGN_NOT_SELF;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_FLOW_NOT_STARTED;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_FLOW_TASK_NOT_EXISTS;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_ASSIGNEE;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_EXISTS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * 工单流转接口（分派 / 接单 / 处理完成 / 验收）的 Flowable 集成测试
 *
 * 装配与 {@code TicketFlowListenerTest} 相同：真实 H2 + 真实 Flowable 引擎 + 真实 bpm 服务 + 监听器，
 * 只把候选人计算（{@link BpmTaskCandidateInvoker}）与其它模块的 Service Mock 掉。
 *
 * 覆盖 brief 要求的完整链路：创建 → 分派 → 接单 → 处理完成 → 验收通过 → 关闭；
 * 以及两条驳回链路：验收驳回回到处理中（3 → 2）、处理人退回重新分派（→ 1）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, classes = TicketTaskFlowTest.Application.class)
@ActiveProfiles("unit-test")
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:itsm-task-flow-testdb;MODE=LEGACY;DATABASE_TO_UPPER=false;NON_KEYWORDS=value,day",
        "spring.sql.init.mode=never",
        "flowable.async-executor-activate=false"
})
@Sql(scripts = "/sql/flowable/create_tables.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
@Sql(scripts = "/sql/flowable/clean.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
public class TicketTaskFlowTest {

    private static final Long REPORTER_ID = 1L;
    private static final Long REPORTER_DEPT_ID = 100L;
    private static final Long LEADER_ID = 2L;
    private static final Long HANDLER_ID = 3L;
    private static final Long HANDLER_ID_2 = 4L;

    @Import({BaseDbUnitTest.Application.class, BpmFlowableConfiguration.class,
            TicketServiceImpl.class, TicketFlowServiceImpl.class,
            TicketFlowListener.class,
            BpmProcessInstanceApiImpl.class,
            BpmProcessInstanceQueryServiceImpl.class, BpmProcessInstanceUpdateServiceImpl.class,
            BpmTaskQueryServiceImpl.class, BpmTaskUpdateServiceImpl.class,
            BpmTaskEventListener.class, BpmProcessInstanceEventListener.class})
    @ImportAutoConfiguration({ProcessEngineAutoConfiguration.class, ProcessEngineServicesAutoConfiguration.class,
            TransactionAutoConfiguration.class})
    public static class Application {

        @Bean("testBpmTaskCandidateInvoker")
        @Primary
        public BpmTaskCandidateInvoker bpmTaskCandidateInvoker() {
            return mock(BpmTaskCandidateInvoker.class);
        }

        @Bean("bpmCallActivityListener")
        public BpmCallActivityListener bpmCallActivityListener() {
            return new BpmCallActivityListener();
        }
    }

    @MockitoBean
    private BpmProcessDefinitionService processDefinitionService;
    @MockitoBean
    private BpmModelService modelService;
    @MockitoBean
    private BpmCommentService commentService;
    @MockitoBean
    private BpmMessageService messageService;
    @MockitoBean
    private BpmFormService formService;
    @MockitoBean
    private BpmProcessInstanceCopyService processInstanceCopyService;
    @MockitoBean
    private BpmProcessIdRedisDAO processIdRedisDAO;
    @MockitoBean
    private AdminUserApi adminUserApi;
    @MockitoBean
    private SlaService slaService;
    @MockitoBean
    private DeptApi deptApi;
    @MockitoBean
    private BpmCategoryService categoryService;

    @Resource
    private RepositoryService repositoryService;
    @Resource
    private RuntimeService runtimeService;
    @Resource
    private HistoryService historyService;
    @Resource
    private TaskService flowableTaskService;
    @Resource
    private BpmProcessDefinitionInfoMapper processDefinitionMapper;

    @Resource
    private TicketServiceImpl ticketService;
    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private BpmTaskQueryServiceImpl taskQueryService;

    @Resource(name = "testBpmTaskCandidateInvoker")
    private BpmTaskCandidateInvoker taskCandidateInvoker;

    private final BpmProcessDefinitionServiceImpl processDefinitionServiceImpl = new BpmProcessDefinitionServiceImpl();
    private final BpmModelServiceImpl modelServiceImpl = new BpmModelServiceImpl();

    private ValidatorFactory validatorFactory;

    @BeforeEach
    public void setUp() {
        TenantContextHolder.setTenantId(1L);
        // 候选人 Mock：
        // 1. 分派节点（37 发起人部门负责人）→ LEADER_ID
        // 2. 验收节点（36 发起人）→ REPORTER_ID
        // 3. 处理节点（34 审批人自选）→ 读取基座写入的 PROCESS_APPROVE_USER_SELECT_ASSIGNEES，
        //    模拟真实 BpmTaskCandidateApproveUserSelectStrategy，从而能验证「重新分派」是否真的换了处理人
        reset(taskCandidateInvoker);
        when(taskCandidateInvoker.calculateUsersByTask(any())).thenAnswer(invocation -> {
            DelegateExecution execution = invocation.getArgument(0);
            String activityId = execution.getCurrentActivityId();
            if (TicketFlowService.TASK_DEFINE_KEY_HANDLE.equals(activityId)) {
                Object variable = execution.getVariable(
                        BpmnVariableConstants.PROCESS_INSTANCE_VARIABLE_APPROVE_USER_SELECT_ASSIGNEES);
                if (variable instanceof Map<?, ?> assignees) {
                    Object handleAssignees = assignees.get(TicketFlowService.TASK_DEFINE_KEY_HANDLE);
                    if (handleAssignees instanceof List<?> userIds && !userIds.isEmpty()) {
                        return Set.of(((Number) userIds.get(0)).longValue());
                    }
                }
                return Set.of(HANDLER_ID);
            }
            if (TicketFlowService.TASK_DEFINE_KEY_ACCEPT.equals(activityId)) {
                return Set.of(REPORTER_ID);
            }
            return Set.of(LEADER_ID);
        });

        validatorFactory = Validation.buildDefaultValidatorFactory();
        ReflectionTestUtils.setField(processDefinitionServiceImpl, "repositoryService", repositoryService);
        ReflectionTestUtils.setField(processDefinitionServiceImpl, "processDefinitionMapper", processDefinitionMapper);
        ReflectionTestUtils.setField(processDefinitionServiceImpl, "adminUserApi", adminUserApi);
        ReflectionTestUtils.setField(modelServiceImpl, "repositoryService", repositoryService);
        ReflectionTestUtils.setField(modelServiceImpl, "runtimeService", runtimeService);
        ReflectionTestUtils.setField(modelServiceImpl, "historyService", historyService);
        ReflectionTestUtils.setField(modelServiceImpl, "taskService", flowableTaskService);
        ReflectionTestUtils.setField(modelServiceImpl, "processDefinitionService", processDefinitionServiceImpl);
        ReflectionTestUtils.setField(modelServiceImpl, "bpmFormService", formService);
        ReflectionTestUtils.setField(modelServiceImpl, "categoryService", categoryService);
        ReflectionTestUtils.setField(modelServiceImpl, "taskCandidateInvoker", taskCandidateInvoker);
        ReflectionTestUtils.setField(modelServiceImpl, "processInstanceCopyService", processInstanceCopyService);
        ReflectionTestUtils.setField(modelServiceImpl, "validator", validatorFactory.getValidator());
        when(categoryService.getCategoryListByCodes(any())).thenReturn(List.of(
                new BpmCategoryDO().setCode("ITSM").setName("ITSM 工单")
                        .setStatus(CommonStatusEnum.ENABLE.getStatus())));

        doAnswer(invocation -> repositoryService.createProcessDefinitionQuery()
                .processDefinitionKey(invocation.getArgument(0)).latestVersion().singleResult())
                .when(processDefinitionService).getActiveProcessDefinition(anyString());
        doAnswer(invocation -> repositoryService.createProcessDefinitionQuery()
                .processDefinitionId(invocation.getArgument(0)).singleResult())
                .when(processDefinitionService).getProcessDefinition(anyString());
        doAnswer(invocation -> repositoryService.getBpmnModel(invocation.getArgument(0)))
                .when(processDefinitionService).getProcessDefinitionBpmnModel(anyString());
        doAnswer(invocation -> processDefinitionMapper.selectByProcessDefinitionId(invocation.getArgument(0)))
                .when(processDefinitionService).getProcessDefinitionInfo(anyString());
        doAnswer(invocation -> processDefinitionServiceImpl.canUserStartProcessDefinition(
                invocation.getArgument(0), invocation.getArgument(1)))
                .when(processDefinitionService).canUserStartProcessDefinition(any(), any());
        when(modelService.getBpmnModelByDefinitionId(anyString())).thenAnswer(invocation ->
                repositoryService.getBpmnModel(invocation.getArgument(0)));
        when(adminUserApi.getUser(any())).thenAnswer(invocation -> buildUser(invocation.getArgument(0)));
        when(adminUserApi.getUserList(anyCollection())).thenAnswer(invocation ->
                ((Collection<Long>) invocation.getArgument(0)).stream().map(TicketTaskFlowTest::buildUser).toList());
        when(adminUserApi.getUserMap(anyCollection())).thenAnswer(invocation ->
                ((Collection<Long>) invocation.getArgument(0)).stream()
                        .collect(Collectors.toMap(Function.identity(), TicketTaskFlowTest::buildUser)));
        doAnswer(invocation -> null).when(commentService).createComment(any(), any(), any(), any());

        deployTicketFlow();
    }

    @AfterEach
    public void tearDown() {
        repositoryService.createDeploymentQuery().deploymentKey(TicketFlowService.PROCESS_DEFINITION_KEY).list()
                .forEach(deployment -> repositoryService.deleteDeployment(deployment.getId(), true));
        repositoryService.createModelQuery().modelKey(TicketFlowService.PROCESS_DEFINITION_KEY).list()
                .forEach(model -> repositoryService.deleteModel(model.getId()));
        if (validatorFactory != null) {
            validatorFactory.close();
        }
        TenantContextHolder.clear();
    }

    // ========== 完整链路 ==========

    @Test
    public void testLifecycle_createAssignAcceptCompleteApprove() {
        // 1. 创建工单 → 分派节点任务创建 → 1 已分配
        Long ticketId = createTicket();
        TicketDO created = ticketMapper.selectById(ticketId);
        assertNotNull(created.getProcessInstanceId());
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), created.getStatus());
        assertNull(created.getAssigneeId());

        // 2. 分派：审批通过分派任务并指定处理人 → 处理人写回工单，流程进入 handle 节点
        ticketService.assignTicket(ticketId, HANDLER_ID, LEADER_ID);
        TicketDO assigned = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), assigned.getStatus());
        assertEquals(HANDLER_ID, assigned.getAssigneeId());
        assertRunningTask(assigned.getProcessInstanceId(), TicketFlowService.TASK_DEFINE_KEY_HANDLE, HANDLER_ID);

        // 3. 接单：1 → 2，写接单时间
        ticketService.acceptTicket(ticketId, HANDLER_ID);
        TicketDO accepted = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), accepted.getStatus());
        assertNotNull(accepted.getAcceptedTime());

        // 4. 处理完成：handle 审批通过 → 验收节点任务创建 → 3 待验收
        ticketService.completeTicket(ticketId, HANDLER_ID);
        TicketDO pendingAccept = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), pendingAccept.getStatus());
        assertRunningTask(pendingAccept.getProcessInstanceId(), TicketFlowService.TASK_DEFINE_KEY_ACCEPT, REPORTER_ID);

        // 5. 验收通过：accept 审批通过 → 网关默认分支 → 流程结束 → 4 已关闭 + 关闭时间 + 解决时间
        ticketService.approveAcceptance(ticketId, REPORTER_ID);
        TicketDO closed = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), closed.getStatus());
        assertNotNull(closed.getClosedTime());
        assertNotNull(closed.getResolvedTime());
        assertNull(runtimeService.createProcessInstanceQuery()
                .processInstanceId(closed.getProcessInstanceId()).singleResult());
    }

    // ========== 分派 ==========

    @Test
    public void testAssignTicket_notExists() {
        assertServiceException(() -> ticketService.assignTicket(999999L, HANDLER_ID, LEADER_ID), TICKET_NOT_EXISTS);
    }

    @Test
    public void testAssignTicket_withoutProcessInstance() {
        // 场景：工单没有流程实例（历史数据/流程未启动）→ 不能执行流转操作
        TicketDO ticket = new TicketDO().setTicketNo("T202612269901").setTitle("登录失败")
                .setContent("无法登录").setStatus(TicketStatusEnum.ASSIGNED.getStatus())
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setReporterId(REPORTER_ID).setReporterDeptId(REPORTER_DEPT_ID).setSlaStatus(0);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);
        assertServiceException(() -> ticketService.assignTicket(ticket.getId(), HANDLER_ID, LEADER_ID),
                TICKET_FLOW_NOT_STARTED);
    }

    @Test
    public void testAssignTicket_repeat_throwsFlowTaskNotExists() {
        // 场景：重复分派（流程已进入 handle 节点，不存在 assign 任务）
        Long ticketId = createTicket();
        ticketService.assignTicket(ticketId, HANDLER_ID, LEADER_ID);
        assertServiceException(() -> ticketService.assignTicket(ticketId, HANDLER_ID_2, LEADER_ID),
                TICKET_FLOW_TASK_NOT_EXISTS, "分派");
        // 断言：处理人未被第二次调用改写
        assertEquals(HANDLER_ID, ticketMapper.selectById(ticketId).getAssigneeId());
    }

    // ========== 接单身份校验 ==========

    @Test
    public void testAcceptTicket_notAssignee_throws() {
        Long ticketId = createTicket();
        ticketService.assignTicket(ticketId, HANDLER_ID, LEADER_ID);
        // 调用：非被分派人接单
        assertServiceException(() -> ticketService.acceptTicket(ticketId, LEADER_ID), TICKET_NOT_ASSIGNEE);
        // 断言：状态未被修改，接单时间为空
        TicketDO ticket = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticket.getStatus());
        assertNull(ticket.getAcceptedTime());
    }

    // ========== 处理完成 ==========

    @Test
    public void testCompleteTicket_notHandler_throwsBaseTaskNotSelf() {
        Long ticketId = createTicket();
        ticketService.assignTicket(ticketId, HANDLER_ID, LEADER_ID);
        ticketService.acceptTicket(ticketId, HANDLER_ID);
        // 调用：不是处理人却提交处理完成 → 基座 validateTask 校验 assignee 失败
        assertServiceException(() -> ticketService.completeTicket(ticketId, LEADER_ID),
                TASK_OPERATE_FAIL_ASSIGN_NOT_SELF);
        // 断言：仍在处理中
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    @Test
    public void testCompleteTicket_notInHandleStage_throws() {
        // 场景：仅创建（流程在分派节点），调用处理完成 → 找不到 handle 任务
        Long ticketId = createTicket();
        assertServiceException(() -> ticketService.completeTicket(ticketId, HANDLER_ID),
                TICKET_FLOW_TASK_NOT_EXISTS, "处理");
    }

    // ========== 验收驳回 ==========

    @Test
    public void testApproveAcceptance_staleRejectedOutcome_stillCloses() {
        // 场景：流程变量里残留 PROCESS_OUTCOME=REJECTED（历史版本用网关驳回、或人工改过变量），
        //      此时「验收通过」必须显式覆盖变量，否则网关会再次回到处理人、工单永远关不掉
        Long ticketId = createTicketToPendingAccept();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        runtimeService.setVariable(processInstanceId, TicketFlowService.VARIABLE_OUTCOME,
                TicketFlowService.OUTCOME_REJECTED);
        // 调用：验收通过
        ticketService.approveAcceptance(ticketId, REPORTER_ID);
        // 断言：流程结束、工单 4 已关闭
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        assertNull(runtimeService.createProcessInstanceQuery().processInstanceId(processInstanceId).singleResult());
    }

    @Test
    public void testRejectAcceptance_backToProcessing_thenApprove() {
        Long ticketId = createTicketToPendingAccept();

        // 1. 验收驳回：accept 节点 rejectReturnTaskId=handle → 回到处理人 → 投影 3 → 2
        ticketService.rejectAcceptance(ticketId, REPORTER_ID, "问题未解决");
        TicketDO rejected = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), rejected.getStatus());
        assertRunningTask(rejected.getProcessInstanceId(), TicketFlowService.TASK_DEFINE_KEY_HANDLE, HANDLER_ID);
        // 断言：驳回不写解决时间（SLA 继续计时）
        assertNull(rejected.getResolvedTime());

        // 2. 再次处理完成 → 3
        ticketService.completeTicket(ticketId, HANDLER_ID);
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());

        // 3. 验收通过 → 4（即使流程实例上残留过驳回动作，也走网关默认分支结束）
        ticketService.approveAcceptance(ticketId, REPORTER_ID);
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    // ========== 处理人退回重新分派 ==========

    @Test
    public void testRejectAssignment_backToAssigned_thenReassignAnotherHandler() {
        Long ticketId = createTicket();
        ticketService.assignTicket(ticketId, HANDLER_ID, LEADER_ID);
        ticketService.acceptTicket(ticketId, HANDLER_ID);

        // 1. 处理人退回：handle 节点 rejectReturnTaskId=assign → 新建分派任务 → 投影 → 1 已分配
        ticketService.rejectAssignment(ticketId, HANDLER_ID, "需要重新分派给网络组");
        TicketDO returned = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), returned.getStatus());
        assertRunningTask(returned.getProcessInstanceId(), TicketFlowService.TASK_DEFINE_KEY_ASSIGN, LEADER_ID);

        // 2. 重新分派给另一个处理人：必须覆盖基座残留的「审批人自选」变量，否则仍会分给旧处理人
        ticketService.assignTicket(ticketId, HANDLER_ID_2, LEADER_ID);
        assertEquals(HANDLER_ID_2, ticketMapper.selectById(ticketId).getAssigneeId());
        assertRunningTask(returned.getProcessInstanceId(), TicketFlowService.TASK_DEFINE_KEY_HANDLE, HANDLER_ID_2);

        // 3. 新处理人接单 → 处理完成 → 验收通过
        ticketService.acceptTicket(ticketId, HANDLER_ID_2);
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        ticketService.completeTicket(ticketId, HANDLER_ID_2);
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        ticketService.approveAcceptance(ticketId, REPORTER_ID);
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    // ========== 工具方法 ==========

    private Long createTicket() {
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("登录失败")
                .setContent("无法登录系统").setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority());
        return ticketService.createTicket(REPORTER_ID, REPORTER_DEPT_ID, reqVO);
    }

    /**
     * 创建一张走到「待验收」的工单：分派 → 接单 → 处理完成
     */
    private Long createTicketToPendingAccept() {
        Long ticketId = createTicket();
        ticketService.assignTicket(ticketId, HANDLER_ID, LEADER_ID);
        ticketService.acceptTicket(ticketId, HANDLER_ID);
        ticketService.completeTicket(ticketId, HANDLER_ID);
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        return ticketId;
    }

    private Task getRunningTask(String processInstanceId) {
        List<Task> tasks = taskQueryService.getRunningTaskListByProcessInstanceId(processInstanceId, null, null);
        assertEquals(1, tasks.size());
        return tasks.get(0);
    }

    private void assertRunningTask(String processInstanceId, String taskDefineKey, Long assigneeId) {
        Task task = getRunningTask(processInstanceId);
        assertEquals(taskDefineKey, task.getTaskDefinitionKey());
        assertEquals(String.valueOf(assigneeId), task.getAssignee());
    }

    private static AdminUserRespDTO buildUser(Long id) {
        return new AdminUserRespDTO().setId(id).setNickname("用户" + id).setDeptId(REPORTER_DEPT_ID)
                .setStatus(CommonStatusEnum.ENABLE.getStatus());
    }

    private void deployTicketFlow() {
        String bpmnXml = cn.hutool.core.io.resource.ResourceUtil.readUtf8Str("bpmn/itsm_ticket_flow.bpmn20.xml");
        BpmModelSaveReqVO reqVO = new BpmModelSaveReqVO();
        reqVO.setBpmnXml(bpmnXml);
        reqVO.setKey(TicketFlowService.PROCESS_DEFINITION_KEY);
        reqVO.setName("ITSM 工单标准流程");
        reqVO.setCategory("ITSM");
        reqVO.setType(BpmModelTypeEnum.BPMN.getType());
        reqVO.setFormType(BpmModelFormTypeEnum.CUSTOM.getType());
        reqVO.setFormCustomCreatePath("/itsm/ticket/create");
        reqVO.setFormCustomViewPath("/itsm/ticket/detail");
        reqVO.setVisible(true);
        reqVO.setManagerUserIds(List.of(1L));
        String modelId = modelServiceImpl.createModel(reqVO);
        modelServiceImpl.deployModel(1L, modelId);
        ProcessDefinition definition = repositoryService.createProcessDefinitionQuery()
                .processDefinitionKey(TicketFlowService.PROCESS_DEFINITION_KEY).active().singleResult();
        assertNotNull(definition);
        BpmProcessDefinitionInfoDO definitionInfo = processDefinitionMapper.selectByProcessDefinitionId(definition.getId());
        assertNotNull(definitionInfo);
    }

}
