package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.bpm.api.task.BpmProcessInstanceApiImpl;
import cn.iocoder.yudao.module.bpm.controller.admin.definition.vo.model.BpmModelSaveReqVO;
import cn.iocoder.yudao.module.bpm.controller.admin.task.vo.task.BpmTaskApproveReqVO;
import cn.iocoder.yudao.module.bpm.controller.admin.task.vo.task.BpmTaskRejectReqVO;
import cn.iocoder.yudao.module.bpm.dal.dataobject.definition.BpmCategoryDO;
import cn.iocoder.yudao.module.bpm.dal.dataobject.definition.BpmProcessDefinitionInfoDO;
import cn.iocoder.yudao.module.bpm.dal.mysql.definition.BpmProcessDefinitionInfoMapper;
import cn.iocoder.yudao.module.bpm.dal.redis.BpmProcessIdRedisDAO;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelFormTypeEnum;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelTypeEnum;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmUserTaskAssignEmptyHandlerTypeEnum;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmUserTaskRejectHandlerTypeEnum;
import cn.iocoder.yudao.module.bpm.enums.task.BpmProcessInstanceStatusEnum;
import cn.iocoder.yudao.module.bpm.enums.task.BpmTaskStatusEnum;
import cn.iocoder.yudao.module.bpm.framework.flowable.config.BpmFlowableConfiguration;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.candidate.BpmTaskCandidateInvoker;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.enums.BpmTaskCandidateStrategyEnum;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.listener.BpmCallActivityListener;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.listener.BpmProcessInstanceEventListener;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.listener.BpmTaskEventListener;
import cn.iocoder.yudao.module.bpm.framework.flowable.core.util.BpmnModelUtils;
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
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.runtime.ProcessInstance;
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

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * 工单流程（BPMN）+ 启动流程实例 的 Flowable 集成测试
 *
 * 参照基座 yudao-module-bpm 的 {@code BaseFlowableUnitTest} 装配（基座测试类未打入 jar，故在本模块内联）：
 * 真实的 H2 + Flowable 引擎 + 真实的 bpm 服务（流程定义、流程实例、任务），其它模块的 Service 由 Mock 代替。
 *
 * 覆盖：
 * 1. 通过基座 {@link BpmModelServiceImpl#createModel} + {@link BpmModelServiceImpl#deployModel} 部署
 *    {@code classpath:bpmn/itsm_ticket_flow.bpmn20.xml}，验证 BPMN 可被真实 Flowable 部署；
 * 2. {@link TicketServiceImpl#createTicket} 在真实 Flowable 引擎上发起流程实例，并回写 {@code processInstanceId}；
 * 3. 流程变量（ticketId / priority / categoryId / tenantId）与 businessKey 正确写入；
 * 4. 流程推进：assign → handle → accept → 网关通过 → 结束；验收驳回回到 handle。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, classes = TicketFlowTest.Application.class)
@ActiveProfiles("unit-test")
@TestPropertySource(properties = {
        // Flowable 8 的 H2 脚本使用旧式 identity 语法，LEGACY 模式兼容该语法；业务表脚本由 @Sql 显式导入
        "spring.datasource.url=jdbc:h2:mem:itsm-flowable-testdb;MODE=LEGACY;DATABASE_TO_UPPER=false;NON_KEYWORDS=value,day",
        "spring.sql.init.mode=never",
        // 关闭异步执行器，定时器由测试显式触发，避免后台线程与测试交错执行
        "flowable.async-executor-activate=false"
})
@Sql(scripts = "/sql/flowable/create_tables.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
@Sql(scripts = "/sql/flowable/clean.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD)
public class TicketFlowTest {

    private static final Long REPORTER_ID = 1L;
    private static final Long REPORTER_DEPT_ID = 100L;
    private static final Long LEADER_ID = 2L;
    private static final Long HANDLER_ID = 3L;

    @Import({BaseDbUnitTest.Application.class, BpmFlowableConfiguration.class,
            TicketServiceImpl.class, TicketFlowServiceImpl.class, BpmProcessInstanceApiImpl.class,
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

        /**
         * 子流程发起人监听器：BPMN 通过 ${bpmCallActivityListener} 引用，需与组件扫描的 Bean 名称一致
         */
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
    @Resource
    private BpmTaskUpdateServiceImpl taskUpdateService;
    @Resource
    private BpmProcessInstanceQueryServiceImpl processInstanceQueryService;
    @Resource
    private BpmProcessInstanceUpdateServiceImpl processInstanceUpdateService;

    @Resource(name = "testBpmTaskCandidateInvoker")
    private BpmTaskCandidateInvoker taskCandidateInvoker;

    /**
     * 真实流程定义 / 模型 Service：与基座 BpmModelDeployFlowableTest 相同的装配方式
     */
    private final BpmProcessDefinitionServiceImpl processDefinitionServiceImpl = new BpmProcessDefinitionServiceImpl();
    private final BpmModelServiceImpl modelServiceImpl = new BpmModelServiceImpl();

    private ValidatorFactory validatorFactory;

    @BeforeEach
    public void setUp() {
        // 0. 租户上下文（生产环境由 TenantContextWebFilter 设置；流程变量 tenantId 从这里兜底）
        TenantContextHolder.setTenantId(1L);
        // 重置候选人计算 Mock：分派节点候选人为 LEADER_ID，处理节点候选人为 HANDLER_ID，验收节点候选人为提交人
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

        // 1. 真实的流程定义、流程模型 Service，依赖的 Flowable、Mapper 使用 Spring 中的真实 Bean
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

        // 2. 流程定义相关查询委托给真实实现（读取部署后写入的 bpm_process_definition_info）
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
                ((Collection<Long>) invocation.getArgument(0)).stream().map(TicketFlowTest::buildUser).toList());
        when(adminUserApi.getUserMap(anyCollection())).thenAnswer(invocation ->
                ((Collection<Long>) invocation.getArgument(0)).stream()
                        .collect(Collectors.toMap(Function.identity(), TicketFlowTest::buildUser)));
        doAnswer(invocation -> null).when(commentService).createComment(any(), any(), any(), any());

        // 3. 部署 BPMN：通过基座 BpmModelService 的真实 createModel + deployModel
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

    // ========== 部署 ==========

    @Test
    public void testDeploy_bpmnValid() {
        // 断言：BPMN 能通过基座的模型部署校验、被真实 Flowable 部署
        ProcessDefinition definition = repositoryService.createProcessDefinitionQuery()
                .processDefinitionKey(TicketFlowService.PROCESS_DEFINITION_KEY).active().singleResult();
        assertNotNull(definition);
        assertEquals("ITSM 工单标准流程", definition.getName());
        // 断言：节点集合（6 个流程节点 + 连线；Task 4 的监听器按 taskDefineKey = assign / handle / accept 匹配）
        assertEquals(List.of("start", "assign", "handle", "accept", "acceptGateway", "end"),
                repositoryService.getBpmnModel(definition.getId()).getMainProcess().getFlowElements().stream()
                        .filter(element -> !(element instanceof org.flowable.bpmn.model.SequenceFlow))
                        .map(element -> element.getId()).toList());
    }

    @Test
    public void testDeploy_candidateAndRejectWiring() {
        // 目的：把 BPMN 与 Task 4/5 的约定钉住（候选人策略、驳回目标、网关默认分支）
        ProcessDefinition definition = repositoryService.createProcessDefinitionQuery()
                .processDefinitionKey(TicketFlowService.PROCESS_DEFINITION_KEY).active().singleResult();
        org.flowable.bpmn.model.BpmnModel bpmnModel = repositoryService.getBpmnModel(definition.getId());

        // 断言：分派节点 = 发起人部门负责人（37），找不到负责人转交流程管理员（4）
        org.flowable.bpmn.model.UserTask assignTask = (org.flowable.bpmn.model.UserTask)
                BpmnModelUtils.getFlowElementById(bpmnModel, TicketFlowService.TASK_DEFINE_KEY_ASSIGN);
        assertEquals(BpmTaskCandidateStrategyEnum.START_USER_DEPT_LEADER.getStrategy(),
                BpmnModelUtils.parseCandidateStrategy(assignTask));
        assertEquals("1", BpmnModelUtils.parseCandidateParam(assignTask));
        assertEquals(BpmUserTaskAssignEmptyHandlerTypeEnum.ASSIGN_ADMIN.getType(),
                BpmnModelUtils.parseAssignEmptyHandlerType(assignTask));

        // 断言：处理节点 = 审批人自选（34），驳回退回分派节点
        org.flowable.bpmn.model.UserTask handleTask = (org.flowable.bpmn.model.UserTask)
                BpmnModelUtils.getFlowElementById(bpmnModel, TicketFlowService.TASK_DEFINE_KEY_HANDLE);
        assertEquals(BpmTaskCandidateStrategyEnum.APPROVE_USER_SELECT.getStrategy(),
                BpmnModelUtils.parseCandidateStrategy(handleTask));
        assertEquals(BpmUserTaskRejectHandlerTypeEnum.RETURN_USER_TASK,
                BpmnModelUtils.parseRejectHandlerType(handleTask));
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ASSIGN, BpmnModelUtils.parseReturnTaskId(handleTask));

        // 断言：验收节点 = 发起人自己（36），驳回退回处理节点
        org.flowable.bpmn.model.UserTask acceptTask = (org.flowable.bpmn.model.UserTask)
                BpmnModelUtils.getFlowElementById(bpmnModel, TicketFlowService.TASK_DEFINE_KEY_ACCEPT);
        assertEquals(BpmTaskCandidateStrategyEnum.START_USER.getStrategy(),
                BpmnModelUtils.parseCandidateStrategy(acceptTask));
        assertEquals(BpmUserTaskRejectHandlerTypeEnum.RETURN_USER_TASK,
                BpmnModelUtils.parseRejectHandlerType(acceptTask));
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_HANDLE, BpmnModelUtils.parseReturnTaskId(acceptTask));

        // 断言：网关默认分支 = 验收通过（flow-accept-approved），驳回分支条件引用 PROCESS_OUTCOME
        org.flowable.bpmn.model.ExclusiveGateway gateway = (org.flowable.bpmn.model.ExclusiveGateway)
                BpmnModelUtils.getFlowElementById(bpmnModel, "acceptGateway");
        assertEquals("flow-accept-approved", gateway.getDefaultFlow());
        org.flowable.bpmn.model.SequenceFlow rejectedFlow = (org.flowable.bpmn.model.SequenceFlow)
                BpmnModelUtils.getFlowElementById(bpmnModel, "flow-accept-rejected");
        assertTrue(rejectedFlow.getConditionExpression().contains(TicketFlowService.VARIABLE_OUTCOME));
    }

    // ========== 创建工单 = 启动流程实例 ==========

    @Test
    public void testCreateTicket_startFlowInstance() {
        // 准备参数
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("登录失败")
                .setContent("无法登录系统").setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority());
        // 调用
        Long ticketId = ticketService.createTicket(REPORTER_ID, REPORTER_DEPT_ID, reqVO);
        // 断言：processInstanceId 已回写
        TicketDO ticket = ticketMapper.selectById(ticketId);
        assertNotNull(ticket.getProcessInstanceId());
        // 断言：Flowable 运行时可查到该实例，且 businessKey = 工单编号
        ProcessInstance instance = runtimeService.createProcessInstanceQuery()
                .processInstanceId(ticket.getProcessInstanceId()).includeProcessVariables().singleResult();
        assertNotNull(instance);
        assertEquals(String.valueOf(ticketId), instance.getBusinessKey());
        assertEquals(TicketFlowService.PROCESS_DEFINITION_KEY, instance.getProcessDefinitionKey());
        assertEquals(String.valueOf(REPORTER_ID), instance.getStartUserId());
        // 断言：流程变量与设计文档 §6.2 一致
        Map<String, Object> variables = instance.getProcessVariables();
        assertEquals(ticketId, ((Number) variables.get(TicketFlowService.VARIABLE_TICKET_ID)).longValue());
        assertEquals(TicketPriorityEnum.HIGH.getPriority(), variables.get(TicketFlowService.VARIABLE_PRIORITY));
        assertEquals(10L, ((Number) variables.get(TicketFlowService.VARIABLE_CATEGORY_ID)).longValue());
        assertEquals(1L, ((Number) variables.get(TicketFlowService.VARIABLE_TENANT_ID)).longValue());
        // 断言：实例停在第一个用户任务「分派」
        Task task = getRunningTask(ticket.getProcessInstanceId());
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ASSIGN, task.getTaskDefinitionKey());
        assertEquals("分派", task.getName());
        // 断言：本测试上下文未注册 TicketFlowListener，故状态仍是 NEW（验证 startFlow 自身不写状态机）；
        //      生产环境由监听器把 assign 节点的 TASK_CREATED 投影为 1 已分配，见 TicketFlowListenerTest
        assertEquals(TicketStatusEnum.NEW.getStatus(), ticket.getStatus());
    }

    @Test
    public void testCreateTicket_flowInstanceQueryByTaskService() {
        // 准备参数
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("打印机故障")
                .setContent("无法打印").setPriority(TicketPriorityEnum.MEDIUM.getPriority());
        // 调用
        Long ticketId = ticketService.createTicket(REPORTER_ID, REPORTER_DEPT_ID, reqVO);
        // 断言：TaskService 能按流程实例查到待办任务
        String processInstanceId = ticketMapper.selectById(ticketId).getProcessInstanceId();
        long count = flowableTaskService.createTaskQuery().processInstanceId(processInstanceId).count();
        assertEquals(1L, count);
    }

    // ========== 流程推进 ==========

    @Test
    public void testFlow_approved_endsProcess() {
        String processInstanceId = createTicketAndGetInstanceId();
        // 1. 分派：选择处理人 HANDLER_ID，进入「处理」节点
        Task assignTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ASSIGN, assignTask.getTaskDefinitionKey());
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派给处理人")
                .setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        Task handleTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_HANDLE, handleTask.getTaskDefinitionKey());
        assertEquals(String.valueOf(HANDLER_ID), handleTask.getAssignee());
        // 2. 处理：处理人完成处理，进入「验收」节点（提交人验收）
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(handleTask.getId()).setReason("已处理"));
        Task acceptTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ACCEPT, acceptTask.getTaskDefinitionKey());
        assertEquals(String.valueOf(REPORTER_ID), acceptTask.getAssignee());
        // 3. 验收：提交人验收通过，网关走默认连线到结束
        taskUpdateService.approveTask(REPORTER_ID, new BpmTaskApproveReqVO().setId(acceptTask.getId())
                .setReason("验收通过")
                .setVariables(Map.of(TicketFlowService.VARIABLE_OUTCOME, TicketFlowService.OUTCOME_APPROVED)));
        // 断言：流程完成、状态为 APPROVE，运行实例已结束
        assertNull(runtimeService.createProcessInstanceQuery().processInstanceId(processInstanceId).singleResult());
        HistoricProcessInstance historic = historyService.createHistoricProcessInstanceQuery()
                .processInstanceId(processInstanceId).includeProcessVariables().singleResult();
        assertNotNull(historic);
        assertEquals(BpmProcessInstanceStatusEnum.APPROVE.getStatus(),
                historic.getProcessVariables().get("PROCESS_STATUS"));
    }

    @Test
    public void testFlow_rejected_returnsToHandle() {
        String processInstanceId = createTicketAndGetInstanceId();
        // 1. 分派 → 处理 → 验收
        Task assignTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派").setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        Task handleTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(handleTask.getId()).setReason("已处理"));
        Task acceptTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ACCEPT, acceptTask.getTaskDefinitionKey());
        // 2. 验收驳回：网关条件 PROCESS_OUTCOME == 'REJECTED' 回到「处理」节点
        taskUpdateService.approveTask(REPORTER_ID, new BpmTaskApproveReqVO().setId(acceptTask.getId())
                .setReason("未修好")
                .setVariables(Map.of(TicketFlowService.VARIABLE_OUTCOME, TicketFlowService.OUTCOME_REJECTED)));
        // 断言：回到处理节点，流程仍在运行
        Task backTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_HANDLE, backTask.getTaskDefinitionKey());
        assertEquals(String.valueOf(HANDLER_ID), backTask.getAssignee());
        assertNotNull(runtimeService.createProcessInstanceQuery().processInstanceId(processInstanceId).singleResult());
        // 3. 重新处理后再次验收通过 → 流程结束
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(backTask.getId()).setReason("已重新处理"));
        Task acceptAgain = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ACCEPT, acceptAgain.getTaskDefinitionKey());
        taskUpdateService.approveTask(REPORTER_ID, new BpmTaskApproveReqVO().setId(acceptAgain.getId())
                .setReason("验收通过")
                .setVariables(Map.of(TicketFlowService.VARIABLE_OUTCOME, TicketFlowService.OUTCOME_APPROVED)));
        assertNull(runtimeService.createProcessInstanceQuery().processInstanceId(processInstanceId).singleResult());
    }

    @Test
    public void testFlow_defaultGatewayFlow_approved() {
        // 场景：验收时未传 PROCESS_OUTCOME 变量，网关应走默认连线（通过）而非报错
        String processInstanceId = createTicketAndGetInstanceId();
        Task assignTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派").setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        Task handleTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(handleTask.getId()).setReason("已处理"));
        Task acceptTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(REPORTER_ID, new BpmTaskApproveReqVO().setId(acceptTask.getId()).setReason("验收通过"));
        // 断言：默认走通过分支，流程结束
        assertNull(runtimeService.createProcessInstanceQuery().processInstanceId(processInstanceId).singleResult());
    }

    @Test
    public void testFlow_rejectTask_returnsToHandleByBpmnConfig() {
        // 目的：验证 BPMN 节点上的 rejectHandlerType=2 + rejectReturnTaskId=handle 生效（Task 5 的「验收不通过」接口依赖它）
        String processInstanceId = createTicketAndGetInstanceId();
        Task assignTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(LEADER_ID, new BpmTaskApproveReqVO().setId(assignTask.getId())
                .setReason("分派").setNextAssignees(Map.of(TicketFlowService.TASK_DEFINE_KEY_HANDLE, List.of(HANDLER_ID))));
        Task handleTask = getRunningTask(processInstanceId);
        taskUpdateService.approveTask(HANDLER_ID, new BpmTaskApproveReqVO().setId(handleTask.getId()).setReason("已处理"));
        Task acceptTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_ACCEPT, acceptTask.getTaskDefinitionKey());
        // 调用：验收不通过（基座 rejectTask 按 BPMN 的 rejectReturnTaskId 退回）
        taskUpdateService.rejectTask(REPORTER_ID, new BpmTaskRejectReqVO().setId(acceptTask.getId()).setReason("未修好"));
        // 断言：回到「处理」节点，且分派给了原处理人
        Task backTask = getRunningTask(processInstanceId);
        assertEquals(TicketFlowService.TASK_DEFINE_KEY_HANDLE, backTask.getTaskDefinitionKey());
        assertEquals(String.valueOf(HANDLER_ID), backTask.getAssignee());
        assertNotNull(runtimeService.createProcessInstanceQuery().processInstanceId(processInstanceId).singleResult());
    }

    // ========== 工具方法 ==========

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
        // 断言：部署后生成流程定义拓展信息
        ProcessDefinition definition = repositoryService.createProcessDefinitionQuery()
                .processDefinitionKey(TicketFlowService.PROCESS_DEFINITION_KEY).active().singleResult();
        assertNotNull(definition);
        BpmProcessDefinitionInfoDO definitionInfo = processDefinitionMapper.selectByProcessDefinitionId(definition.getId());
        assertNotNull(definitionInfo);
    }

    private String createTicketAndGetInstanceId() {
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("登录失败")
                .setContent("无法登录系统").setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority());
        Long ticketId = ticketService.createTicket(REPORTER_ID, REPORTER_DEPT_ID, reqVO);
        return ticketMapper.selectById(ticketId).getProcessInstanceId();
    }

    private Task getRunningTask(String processInstanceId) {
        List<Task> tasks = taskQueryService.getRunningTaskListByProcessInstanceId(processInstanceId, null, null);
        assertEquals(1, tasks.size());
        return tasks.get(0);
    }

    private static AdminUserRespDTO buildUser(Long id) {
        return new AdminUserRespDTO().setId(id).setNickname("用户" + id).setDeptId(REPORTER_DEPT_ID);
    }

}
