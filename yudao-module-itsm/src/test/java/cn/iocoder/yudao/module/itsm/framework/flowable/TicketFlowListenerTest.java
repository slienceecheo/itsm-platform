package cn.iocoder.yudao.module.itsm.framework.flowable;

import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.bpm.api.task.BpmProcessInstanceApiImpl;
import cn.iocoder.yudao.module.bpm.controller.admin.definition.vo.model.BpmModelSaveReqVO;
import cn.iocoder.yudao.module.bpm.controller.admin.task.vo.task.BpmTaskApproveReqVO;
import cn.iocoder.yudao.module.bpm.controller.admin.task.vo.task.BpmTaskRejectReqVO;
import cn.iocoder.yudao.module.bpm.api.event.BpmProcessInstanceStatusEvent;
import cn.iocoder.yudao.module.bpm.enums.task.BpmProcessInstanceStatusEnum;
import cn.iocoder.yudao.module.bpm.dal.dataobject.definition.BpmCategoryDO;
import cn.iocoder.yudao.module.bpm.dal.dataobject.definition.BpmProcessDefinitionInfoDO;
import cn.iocoder.yudao.module.bpm.dal.mysql.definition.BpmProcessDefinitionInfoMapper;
import cn.iocoder.yudao.module.bpm.dal.redis.BpmProcessIdRedisDAO;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelFormTypeEnum;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelTypeEnum;
import cn.iocoder.yudao.module.bpm.framework.flowable.config.BpmFlowableConfiguration;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.candidate.BpmTaskCandidateInvoker;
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
import cn.iocoder.yudao.module.itsm.service.ticket.TicketFlowService;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketFlowServiceImpl;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketServiceImpl;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.annotation.Resource;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.impl.event.FlowableEntityEventImpl;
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
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_EXISTS;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_STATUS_CHANGED;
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
 * {@link TicketFlowListener} 状态投影 + {@link TicketServiceImpl#acceptTicket} 的 Flowable 集成测试
 *
 * 装配同 {@code TicketFlowTest}：真实 H2 + Flowable 引擎 + 真实 bpm 服务。
 * 本测试额外把 {@link TicketFlowListener} 与 {@code BpmProcessInstanceEventPublisher} 注册进 Spring 上下文，
 * 使得：
 * 1. {@code BpmFlowableConfiguration} 通过 {@code ObjectProvider<FlowableEventListener>} 自动把监听器挂到 Flowable 事件总线；
 * 2. 流程结束时 {@code BpmProcessInstanceUpdateServiceImpl#processProcessInstanceCompleted} 发布的
 *    {@code BpmProcessInstanceStatusEvent} 会被 {@link TicketFlowListener} 的 ApplicationListener 分支收到 → 工单关闭。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, classes = TicketFlowListenerTest.Application.class)
@ActiveProfiles("unit-test")
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:itsm-listener-testdb;MODE=LEGACY;DATABASE_TO_UPPER=false;NON_KEYWORDS=value,day",
        "spring.sql.init.mode=never",
        "flowable.async-executor-activate=false"
})
@Sql(scripts = "/sql/flowable/create_tables.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
@Sql(scripts = "/sql/flowable/clean.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
public class TicketFlowListenerTest {

    private static final Long REPORTER_ID = 1L;
    private static final Long REPORTER_DEPT_ID = 100L;
    private static final Long LEADER_ID = 2L;
    private static final Long HANDLER_ID = 3L;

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
            BpmTaskCandidateInvoker invoker = mock(BpmTaskCandidateInvoker.class);
            when(invoker.calculateUsersByTask(any())).thenReturn(Set.of(LEADER_ID));
            return invoker;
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
    private TicketFlowListener ticketFlowListener;

    @Resource
    private BpmTaskQueryServiceImpl taskQueryService;
    @Resource
    private BpmTaskUpdateServiceImpl taskUpdateService;

    @Resource(name = "testBpmTaskCandidateInvoker")
    private BpmTaskCandidateInvoker taskCandidateInvoker;

    private final BpmProcessDefinitionServiceImpl processDefinitionServiceImpl = new BpmProcessDefinitionServiceImpl();
    private final BpmModelServiceImpl modelServiceImpl = new BpmModelServiceImpl();

    private ValidatorFactory validatorFactory;

    @BeforeEach
    public void setUp() {
        TenantContextHolder.setTenantId(1L);
        reset(taskCandidateInvoker);
        when(taskCandidateInvoker.calculateUsersByTask(any())).thenAnswer(invocation -> {
            DelegateExecution execution = invocation.getArgument(0);
            String activityId = execution.getCurrentActivityId();
            if (TicketFlowService.TASK_DEFINE_KEY_HANDLE.equals(activityId)) {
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
                ((Collection<Long>) invocation.getArgument(0)).stream().map(TicketFlowListenerTest::buildUser).toList());
        when(adminUserApi.getUserMap(anyCollection())).thenAnswer(invocation ->
                ((Collection<Long>) invocation.getArgument(0)).stream()
                        .collect(Collectors.toMap(Function.identity(), TicketFlowListenerTest::buildUser)));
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

    // ========== 状态投影：全链路 ==========

    @Test
    public void testProjection_fullLifecycle() {
        // 1. 创建工单并启动流程
        Long ticketId = createTicket();
        TicketDO ticket = ticketMapper.selectById(ticketId);
        String processInstanceId = ticket.getProcessInstanceId();
        assertNotNull(processInstanceId);
        // 断言：createTicket 自身插入时状态为 NEW；随后实际流程启动会在同一事务内创建 assign 任务，
        //       TASK_CREATED 投影把状态改为 ASSIGNED（1）
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticket.getStatus());

        // 2. 接单：1 → 2，写 acceptedTime
        ticketService.acceptTicket(ticketId, HANDLER_ID);
        TicketDO accepted = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), accepted.getStatus());
        assertNotNull(accepted.getAcceptedTime());

        // 3. 分派：assign 审批通过并选定 handle 处理人 → handle 任务创建 → 状态保持 PROCESSING（handle 不投影）
        Task assignTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ASSIGN, assignTask.getTaskDefinitionKey());
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派给处理人")
                .setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        Task handleTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_HANDLE, handleTask.getTaskDefinitionKey());
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticketMapper.selectById(ticketId).getStatus());

        // 4. 处理完成 → accept 任务创建 → 状态 3 PENDING_ACCEPT
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(handleTask.getId()).setReason("已处理"));
        Task acceptTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ACCEPT, acceptTask.getTaskDefinitionKey());
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());

        // 5. 验收通过 → 流程结束（PROCESS_COMPLETED → BpmProcessInstanceEventListener → BpmProcessInstanceStatusEvent）
        //    → 状态 4 CLOSED
        taskUpdateService.approveTask(REPORTER_ID, new BpmTaskApproveReqVO().setId(acceptTask.getId())
                .setReason("验收通过")
                .setVariables(Map.of(TicketFlowService.VARIABLE_OUTCOME, TicketFlowService.OUTCOME_APPROVED)));
        TicketDO closed = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), closed.getStatus());
        assertNotNull(closed.getClosedTime());
    }

    @Test
    public void testProjection_flowStart_setsAssigned() {
        // 场景：仅创建工单，就应通过 assign 节点的 TASK_CREATED 投影到 ASSIGNED
        Long ticketId = createTicket();
        TicketDO ticket = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticket.getStatus());
        Task task = getRunningTask(ticket.getProcessInstanceId());
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ASSIGN, task.getTaskDefinitionKey());
    }

    // ========== 接单 acceptTicket ==========

    @Test
    public void testAcceptTicket_success() {
        Long ticketId = createTicket();
        // 调用
        ticketService.acceptTicket(ticketId, HANDLER_ID);
        // 断言：状态 1 → 2，接单时间已写入
        TicketDO ticket = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticket.getStatus());
        assertNotNull(ticket.getAcceptedTime());
    }

    @Test
    public void testAcceptTicket_alreadyProcessing_throwsStatusChanged() {
        Long ticketId = createTicket();
        ticketService.acceptTicket(ticketId, HANDLER_ID);
        LocalDateTime acceptedTime = ticketMapper.selectById(ticketId).getAcceptedTime();
        // 调用第二次：状态已是 PROCESSING，CAS（要求 ASSIGNED）命中 0 行 → 抛 TICKET_STATUS_CHANGED
        assertServiceException(() -> ticketService.acceptTicket(ticketId, HANDLER_ID), TICKET_STATUS_CHANGED);
        // 断言：状态不变，且不覆盖首次接单时间
        TicketDO ticket = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticket.getStatus());
        assertEquals(acceptedTime, ticket.getAcceptedTime());
    }

    @Test
    public void testAcceptTicket_notAssigned_throwsStatusChanged() {
        // 准备：直接插入一张 NEW 状态的工单（无流程）
        TicketDO ticket = new TicketDO().setTicketNo("T202612260001").setTitle("登录失败")
                .setContent("无法登录").setStatus(TicketStatusEnum.NEW.getStatus())
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setReporterId(REPORTER_ID).setReporterDeptId(REPORTER_DEPT_ID).setSlaStatus(0);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);
        // 调用，并断言：0 → 2 不允许（CAS 只认 ASSIGNED → PROCESSING）
        assertServiceException(() -> ticketService.acceptTicket(ticket.getId(), HANDLER_ID), TICKET_STATUS_CHANGED);
        // 断言：状态未被修改
        assertEquals(TicketStatusEnum.NEW.getStatus(), ticketMapper.selectById(ticket.getId()).getStatus());
    }

    @Test
    public void testAcceptTicket_notExists() {
        assertServiceException(() -> ticketService.acceptTicket(999999L, HANDLER_ID), TICKET_NOT_EXISTS);
    }

    // ========== 幂等 ==========

    @Test
    public void testListener_taskCreated_replayedIdempotent() {
        Long ticketId = createTicket();
        TicketDO ticket = ticketMapper.selectById(ticketId);
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticket.getStatus());
        // 手工重放同一个 TASK_CREATED（assign 节点）两次：条件更新 status<>? 命中 0 行，不报错、状态不变
        ticketFlowListener.onEvent(buildTaskCreatedEvent(ticket.getProcessInstanceId(),
                TicketFlowService.TASK_DEFINE_KEY_ASSIGN));
        ticketFlowListener.onEvent(buildTaskCreatedEvent(ticket.getProcessInstanceId(),
                TicketFlowService.TASK_DEFINE_KEY_ASSIGN));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    @Test
    public void testListener_taskCreated_acceptReplayedIdempotent() {
        // 场景：TASK_CREATED(accept) 时工单已是 PENDING_ACCEPT（3），重放后仍是 3
        Long ticketId = createTicket();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        ticketFlowListener.onEvent(buildTaskCreatedEvent(processInstanceId, TicketFlowService.TASK_DEFINE_KEY_ACCEPT));
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        ticketFlowListener.onEvent(buildTaskCreatedEvent(processInstanceId, TicketFlowService.TASK_DEFINE_KEY_ACCEPT));
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    // ========== 边界 / 无关流程 ==========

    @Test
    public void testListener_unknownProcessInstance_ignored() {
        // 场景：查不到工单（非 itsm 流程或脏事件）时直接忽略，不抛异常
        ticketFlowListener.onEvent(buildTaskCreatedEvent("not-a-itsm-process-instance",
                TicketFlowService.TASK_DEFINE_KEY_ASSIGN));
        // 断言：没有抛异常即可（null 安全）
        assertNull(ticketMapper.selectByProcessInstanceId("not-a-itsm-process-instance"));
    }

    @Test
    public void testListener_unrelatedProcessDefinition_doesNotTouchTickets() {
        // 场景：另一个流程定义（非 itsm_ticket_flow）触发的 TASK_CREATED，不应修改任何工单状态
        Long ticketId = createTicket();
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 1. 不存在的流程实例 → 查不到工单 → 忽略
        ticketFlowListener.onEvent(buildTaskCreatedEvent("other-process-instance",
                TicketFlowService.TASK_DEFINE_KEY_ACCEPT));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 2. 真实存在的其它流程定义：其 processInstanceId 不关联工单，但 businessKey 被故意设成工单编号；
        //    监听器只在流程定义 key = itsm_ticket_flow 时才用 businessKey 兜底，所以不会误改该工单
        org.flowable.engine.repository.Deployment deployment = repositoryService.createDeployment()
                .key("other_flow").name("其它流程").addString("other_flow.bpmn20.xml",
                        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                                + "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" "
                                + "targetNamespace=\"http://test\">"
                                + "<process id=\"other_flow\" name=\"其它流程\" isExecutable=\"true\">"
                                + "<startEvent id=\"start\"/>"
                                + "<userTask id=\"accept\" name=\"其它验收\"/>"
                                + "<endEvent id=\"end\"/>"
                                + "<sequenceFlow id=\"f1\" sourceRef=\"start\" targetRef=\"accept\"/>"
                                + "<sequenceFlow id=\"f2\" sourceRef=\"accept\" targetRef=\"end\"/>"
                                + "</process></definitions>").deploy();
        try {
            org.flowable.engine.runtime.ProcessInstance other = runtimeService.createProcessInstanceBuilder()
                    .processDefinitionKey("other_flow").businessKey(String.valueOf(ticketId)).start();
            Task otherTask = flowableTaskService.createTaskQuery().processInstanceId(other.getId()).singleResult();
            assertEquals(TicketFlowService.TASK_DEFINE_KEY_ACCEPT, otherTask.getTaskDefinitionKey());
            // 事件总线上的 TASK_CREATED(accept) 已由监听器收到：流程定义 key 不匹配 → 不改工单
            ticketFlowListener.onEvent(buildTaskCreatedEvent(other.getId(),
                    TicketFlowService.TASK_DEFINE_KEY_ACCEPT));
            assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        } finally {
            repositoryService.deleteDeployment(deployment.getId(), true);
        }
    }

    @Test
    public void testListener_taskCreated_handleFromAssigned_doesNotChangeStatus() {
        // 场景：首次分派到处理节点（handle），此时状态是 1 已分配 —— 不投影，等处理人「接单」（1 → 2）
        Long ticketId = createTicket();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        ticketFlowListener.onEvent(buildTaskCreatedEvent(processInstanceId, TicketFlowService.TASK_DEFINE_KEY_HANDLE));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    // ========== 终态保护 / 非通过事件 ==========

    @Test
    public void testListener_lateTaskEvent_doesNotReopenClosedTicket() {
        // 场景：工单已关闭（4）后，迟到的 TASK_CREATED（如流程结束前排队的事件重放）不能把它拉回 1/3
        Long ticketId = createTicket();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        ticketMapper.updateById(new TicketDO().setId(ticketId).setStatus(TicketStatusEnum.CLOSED.getStatus()));
        ticketFlowListener.onEvent(buildTaskCreatedEvent(processInstanceId, TicketFlowService.TASK_DEFINE_KEY_ASSIGN));
        ticketFlowListener.onEvent(buildTaskCreatedEvent(processInstanceId, TicketFlowService.TASK_DEFINE_KEY_ACCEPT));
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    @Test
    public void testListener_cancelStatusEvent_doesNotCloseTicket() {
        // 场景：流程实例以 CANCEL（取消）结束，不应把工单关闭（映射表只把「网关通过」投影为已关闭）
        Long ticketId = createTicket();
        ticketFlowListener.onEvent(new BpmProcessInstanceStatusEvent(this)
                .setId(ticketMapper.selectById(ticketId).getProcessInstanceId())
                .setProcessDefinitionKey(TicketFlowService.PROCESS_DEFINITION_KEY)
                .setBusinessKey(String.valueOf(ticketId))
                .setStatus(BpmProcessInstanceStatusEnum.CANCEL.getStatus()));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    @Test
    public void testListener_statusEventReplayed_closesIdempotently() {
        // 场景：同一个「通过」事件重放：只写一次 closedTime，不覆盖首次关闭时间
        Long ticketId = createTicket();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        BpmProcessInstanceStatusEvent event = new BpmProcessInstanceStatusEvent(this)
                .setId(processInstanceId)
                .setProcessDefinitionKey(TicketFlowService.PROCESS_DEFINITION_KEY)
                .setBusinessKey(String.valueOf(ticketId))
                .setStatus(BpmProcessInstanceStatusEnum.APPROVE.getStatus());
        ticketFlowListener.onEvent(event);
        LocalDateTime closedTime = ticketMapper.selectById(ticketId).getClosedTime();
        assertNotNull(closedTime);
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 重放：仍是 CLOSED，closedTime 不被覆盖
        ticketFlowListener.onEvent(event);
        assertEquals(closedTime, ticketMapper.selectById(ticketId).getClosedTime());
    }

    @Test
    public void testListener_statusEvent_unrelatedProcessDefinition_ignored() {
        // 场景：非 itsm_ticket_flow 的流程结果事件 → 父类按 processDefinitionKey 过滤，不处理
        Long ticketId = createTicket();
        ticketFlowListener.onApplicationEvent(new BpmProcessInstanceStatusEvent(this)
                .setId(ticketMapper.selectById(ticketId).getProcessInstanceId())
                .setProcessDefinitionKey("other_process")
                .setBusinessKey(String.valueOf(ticketId))
                .setStatus(BpmProcessInstanceStatusEnum.APPROVE.getStatus()));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    @Test
    public void testListener_onEventWithNullEventOrWrongType_ignored() {
        // 覆盖 onEvent 的防御分支：null 事件 / 非 TASK_CREATED 事件 / 实体不是 Task 的事件，都应静默忽略
        ticketFlowListener.onEvent((FlowableEvent) null);
        ticketFlowListener.onEvent(new FlowableEntityEventImpl(new Object(), FlowableEngineEventType.PROCESS_CREATED));
        ticketFlowListener.onEvent(new FlowableEntityEventImpl(new Object(), FlowableEngineEventType.TASK_CREATED));
        // 断言：没有抛异常即可（若抛异常本用例会失败）
    }

    @Test
    public void testListener_registeredOnFlowableEventBus() {
        // 目的：验证基座 BpmFlowableConfiguration 用 ObjectProvider<FlowableEventListener> 自动注册生效。
        // 本测试上下文没有直接调用监听器，所有状态变化都只能来自 Flowable 事件总线回调（TASK_CREATED）
        // 与 BpmProcessInstanceStatusEvent 发布（流程结束）
        Long ticketId = createTicket();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        // 1. 创建工单 → 事件总线回调 TASK_CREATED(assign) → 1
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 2. 分派 → handle 任务创建（不投影）→ 仍为 1
        Task assignTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派").setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 3. 处理完成 → 事件总线回调 TASK_CREATED(accept) → 3
        Task handleTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(handleTask.getId()).setReason("已处理"));
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 4. 验收通过 → 流程结束 → 基座发布 BpmProcessInstanceStatusEvent(APPROVE) → 4
        Task acceptTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(REPORTER_ID, new BpmTaskApproveReqVO().setId(acceptTask.getId())
                .setReason("验收通过")
                .setVariables(Map.of(TicketFlowService.VARIABLE_OUTCOME, TicketFlowService.OUTCOME_APPROVED)));
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    @Test
    public void testProjection_handleRejectToAssign_returnsToAssigned() {
        // 场景：处理人把任务退回分派节点（BPMN handle.rejectReturnTaskId=assign）→ TASK_CREATED(assign) → 回 1 已分配。
        //      这覆盖设计文档 §6.3「ACTIVITY_CANCELLED（退回）→ 回 1 已分配」，但用「新任务创建」而非取消事件实现，
        //      因此不需要监听 ACTIVITY_CANCELLED，也天然幂等。
        Long ticketId = createTicket();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        Task assignTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派").setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        ticketService.acceptTicket(ticketId, HANDLER_ID);
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 处理人退回分派节点
        Task handleTask = getRunningTask(processInstanceId);
        taskUpdateService.rejectTask(HANDLER_ID, new BpmTaskRejectReqVO()
                .setId(handleTask.getId()).setReason("需要重新分派"));
        Task backToAssign = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ASSIGN, backToAssign.getTaskDefinitionKey());
        // 断言：回到 1 已分配（等重新分派 + 接单）
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    // ========== 投影与流程节点解耦（ACTIVITY_CANCELLED / 驳回回到 handle） ==========

    @Test
    public void testProjection_rejectBackToHandle_projectToProcessing() {
        // 场景：验收驳回回到 handle（TASK_CREATED(handle)）→ 回 2 处理中（设计文档 §6.4「驳回回到处理中时继续计时」）；
        //      再处理完 → accept 任务重建 → 仍投影为 3
        Long ticketId = createTicket();
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        Task assignTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派").setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        Task handleTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(handleTask.getId()).setReason("已处理"));
        Task acceptTask = getRunningTask(processInstanceId);
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 验收驳回 → 回到 handle → 2 处理中
        taskUpdateService.approveTask(REPORTER_ID, new BpmTaskApproveReqVO().setId(acceptTask.getId())
                .setReason("未修好")
                .setVariables(Map.of(TicketFlowService.VARIABLE_OUTCOME, TicketFlowService.OUTCOME_REJECTED)));
        Task backTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_HANDLE, backTask.getTaskDefinitionKey());
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticketMapper.selectById(ticketId).getStatus());
        // 再次处理完成 → accept 任务重建 → 3 待验收
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(backTask.getId()).setReason("已重新处理"));
        assertEquals(TicketStatusEnum.PENDING_ACCEPT.getStatus(), ticketMapper.selectById(ticketId).getStatus());
    }

    // ========== 工具方法 ==========

    private Long createTicket() {
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("登录失败")
                .setContent("无法登录系统").setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority());
        return ticketService.createTicket(REPORTER_ID, REPORTER_DEPT_ID, reqVO);
    }

    private Task getRunningTask(String processInstanceId) {
        List<Task> tasks = taskQueryService.getRunningTaskListByProcessInstanceId(processInstanceId, null, null);
        assertEquals(1, tasks.size());
        return tasks.get(0);
    }

    private static FlowableEntityEventImpl buildTaskCreatedEvent(String processInstanceId, String taskDefinitionKey) {
        Task task = mock(Task.class);
        when(task.getTaskDefinitionKey()).thenReturn(taskDefinitionKey);
        when(task.getProcessInstanceId()).thenReturn(processInstanceId);
        FlowableEntityEventImpl event = new FlowableEntityEventImpl(task, FlowableEngineEventType.TASK_CREATED);
        event.setProcessInstanceId(processInstanceId);
        return event;
    }

    private static AdminUserRespDTO buildUser(Long id) {
        return new AdminUserRespDTO().setId(id).setNickname("用户" + id).setDeptId(REPORTER_DEPT_ID);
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
