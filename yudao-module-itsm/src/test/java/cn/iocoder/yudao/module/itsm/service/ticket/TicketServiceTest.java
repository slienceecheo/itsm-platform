package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateService;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertPojoEquals;
import static cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertServiceException;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_ASSIGNEE;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_EXISTS;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_STATUS_CHANGED;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_STATUS_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketServiceImpl} 的单元测试类
 */
@Import(TicketServiceImpl.class)
public class TicketServiceTest extends BaseDbUnitTest {

    private static final DateTimeFormatter TICKET_NO_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");

    @Resource
    private TicketServiceImpl ticketService;

    @Resource
    private TicketMapper ticketMapper;

    @MockitoBean
    private TicketFlowService ticketFlowService;

    @MockitoBean
    private BpmTaskQueryService bpmTaskQueryService;

    @MockitoBean
    private BpmTaskUpdateService bpmTaskUpdateService;

    @MockitoBean
    private BpmProcessInstanceUpdateService bpmProcessInstanceUpdateService;

    @MockitoBean
    private AdminUserApi adminUserApi;

    @MockitoBean
    private SlaService slaService;

    // ========== createTicket ==========

    @Test
    public void testCreateTicket_success() {
        // 准备参数
        TicketCreateReqVO reqVO = new TicketCreateReqVO().setTitle("登录失败")
                .setContent("无法登录系统").setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority());
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-1");
        // 调用
        Long id = ticketService.createTicket(1L, 100L, reqVO);
        // 断言：工单号 T + yyyyMMdd + 4 位序号
        assertNotNull(id);
        TicketDO ticket = ticketMapper.selectById(id);
        assertEquals("T" + LocalDate.now().format(TICKET_NO_DATE_FORMATTER) + "0001", ticket.getTicketNo());
        // 断言：初始状态、提交人快照
        assertEquals(TicketStatusEnum.NEW.getStatus(), ticket.getStatus());
        assertEquals(1L, ticket.getReporterId());
        assertEquals(100L, ticket.getReporterDeptId());
        assertEquals(0, ticket.getSlaStatus());
        assertNull(ticket.getAssigneeId());
        // 断言：流程实例编号已回写
        assertEquals("process-instance-1", ticket.getProcessInstanceId());
        // 断言：业务字段
        assertEquals("登录失败", ticket.getTitle());
        assertEquals("无法登录系统", ticket.getContent());
        assertEquals(10L, ticket.getCategoryId());
        assertEquals(TicketPriorityEnum.HIGH.getPriority(), ticket.getPriority());
    }

    @Test
    public void testCreateTicket_slaDueTimeFromRule() {
        // 准备参数：SLA 规则（分类 10 + 高优先级 → 120 分钟）
        TicketCreateReqVO reqVO = buildCreateReqVO("登录失败").setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority());
        LocalDateTime dueTime = LocalDateTime.of(2026, 12, 26, 12, 0);
        when(slaService.calculateSlaDueTime(eq(10L), eq(TicketPriorityEnum.HIGH.getPriority()), any(LocalDateTime.class)))
                .thenReturn(dueTime);
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-sla");
        // 调用
        Long id = ticketService.createTicket(1L, 100L, reqVO);
        // 断言：建单时按规则写入 sla_due_time，sla_status 仍为 0 正常
        TicketDO ticket = ticketMapper.selectById(id);
        assertEquals(dueTime, ticket.getSlaDueTime());
        assertEquals(0, ticket.getSlaStatus());
        // 断言：计算截止时间用的是建单时间（与 create_time 一致，只要求同一次调用传入非空时间）
        verify(slaService).calculateSlaDueTime(eq(10L), eq(TicketPriorityEnum.HIGH.getPriority()), any(LocalDateTime.class));
    }

    @Test
    public void testCreateTicket_noSlaRule_dueTimeNull() {
        // 场景：没有匹配的 SLA 规则（SlaService 返回 null）→ 工单没有 SLA，扫描不会处理它
        TicketCreateReqVO reqVO = buildCreateReqVO("没有 SLA 规则的工单").setCategoryId(99L);
        when(slaService.calculateSlaDueTime(eq(99L), eq(TicketPriorityEnum.MEDIUM.getPriority()), any(LocalDateTime.class)))
                .thenReturn(null);
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-no-sla");
        // 调用
        Long id = ticketService.createTicket(1L, 100L, reqVO);
        // 断言
        TicketDO ticket = ticketMapper.selectById(id);
        assertNull(ticket.getSlaDueTime());
        assertEquals(0, ticket.getSlaStatus());
    }

    @Test
    public void testCreateTicket_withAssignee_ignored() {
        // 准备参数：创建时传了 assigneeId —— 必须被忽略，不能落库
        // （handle 节点是审批人自选，只有 assign 才会把任务分给处理人；创建时落库会造成「状态已分配但任务无处理人」的半坏状态）
        TicketCreateReqVO reqVO = buildCreateReqVO("打印机故障").setAssigneeId(200L);
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-2");
        // 调用
        Long id = ticketService.createTicket(1L, 100L, reqVO);
        // 断言：工单表 assignee_id 为 null（处理人只能通过 assign 接口分派）
        assertNull(ticketMapper.selectById(id).getAssigneeId());
    }

    @Test
    public void testCreateTicket_ticketNoIncrement() {
        // 准备参数
        String prefix = "T" + LocalDate.now().format(TICKET_NO_DATE_FORMATTER);
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-3", "process-instance-4");
        // 调用：连续创建 2 张工单
        Long id1 = ticketService.createTicket(1L, 100L, buildCreateReqVO("第一个工单"));
        Long id2 = ticketService.createTicket(1L, 100L, buildCreateReqVO("第二个工单"));
        // 断言：当日序号自增
        assertEquals(prefix + "0001", ticketMapper.selectById(id1).getTicketNo());
        assertEquals(prefix + "0002", ticketMapper.selectById(id2).getTicketNo());
    }

    @Test
    public void testCreateTicket_startFlowFailed_rollback() {
        // 准备参数：启动流程失败
        TicketCreateReqVO reqVO = buildCreateReqVO("流程启动失败");
        when(ticketFlowService.startFlow(any())).thenThrow(new RuntimeException("流程启动失败"));
        // 调用，并断言：异常向上抛出
        assertThrows(RuntimeException.class, () -> ticketService.createTicket(1L, 100L, reqVO));
        // 断言：工单插入随事务回滚，没有残留数据
        assertEquals(0L, ticketMapper.selectCount());
    }

    // ========== getTicket ==========

    @Test
    public void testGetTicket_success() {
        // mock 数据
        TicketDO ticket = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 调用
        TicketDO result = ticketService.getTicket(ticket.getId());
        // 断言：忽略时间、逻辑删除字段（H2 只存微秒；deleted 由 DB 默认值填充）
        assertNotNull(result);
        assertPojoEquals(ticket, result, "createTime", "updateTime", "deleted");
    }

    @Test
    public void testGetTicket_notExists() {
        // 调用，并断言
        assertNull(ticketService.getTicket(1L));
    }

    // ========== getTicketPage ==========

    @Test
    public void testGetTicketPage_noFilter() {
        // mock 数据
        TicketDO ticket1 = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO ticket2 = insertTicket("T202612260002", "打印机故障", TicketStatusEnum.ASSIGNED, TicketPriorityEnum.HIGH);
        TicketDO ticket3 = insertTicket("T202612260003", "网络中断", TicketStatusEnum.PROCESSING, TicketPriorityEnum.URGENT);
        // 调用
        PageResult<TicketDO> pageResult = ticketService.getTicketPage(new TicketPageReqVO());
        // 断言：默认按 id 倒序返回全部（H2 的雪花 id 顺序不与插入顺序严格一致，故用集合断言）
        assertEquals(3L, pageResult.getTotal());
        assertEquals(3, pageResult.getList().size());
        assertEquals(Set.of(ticket1.getId(), ticket2.getId(), ticket3.getId()),
                pageResult.getList().stream().map(TicketDO::getId).collect(Collectors.toSet()));
    }

    @Test
    public void testGetTicketPage_status() {
        // mock 数据
        insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO assigned = insertTicket("T202612260002", "打印机故障", TicketStatusEnum.ASSIGNED, TicketPriorityEnum.HIGH);
        // 准备参数
        TicketPageReqVO reqVO = new TicketPageReqVO();
        reqVO.setStatus(TicketStatusEnum.ASSIGNED.getStatus());
        // 调用
        PageResult<TicketDO> pageResult = ticketService.getTicketPage(reqVO);
        // 断言
        assertEquals(1L, pageResult.getTotal());
        assertEquals(assigned.getId(), pageResult.getList().get(0).getId());
    }

    @Test
    public void testGetTicketPage_priority() {
        // mock 数据
        TicketDO high = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.HIGH);
        insertTicket("T202612260002", "打印机故障", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 准备参数
        TicketPageReqVO reqVO = new TicketPageReqVO();
        reqVO.setPriority(TicketPriorityEnum.HIGH.getPriority());
        // 调用
        PageResult<TicketDO> pageResult = ticketService.getTicketPage(reqVO);
        // 断言
        assertEquals(1L, pageResult.getTotal());
        assertEquals(high.getId(), pageResult.getList().get(0).getId());
    }

    @Test
    public void testGetTicketPage_keyword() {
        // mock 数据：标题、内容各命中一条
        TicketDO titleMatch = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO contentMatch = insertTicket("T202612260002", "打印机故障", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        contentMatch.setContent("登录页无法打开，可能是 SSO 异常");
        ticketMapper.updateById(contentMatch);
        insertTicket("T202612260003", "网络中断", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 准备参数
        TicketPageReqVO reqVO = new TicketPageReqVO();
        reqVO.setKeyword("登录");
        // 调用
        PageResult<TicketDO> pageResult = ticketService.getTicketPage(reqVO);
        // 断言：标题 OR 内容模糊匹配
        assertEquals(2L, pageResult.getTotal());
        assertEquals(Set.of(titleMatch.getId(), contentMatch.getId()),
                pageResult.getList().stream().map(TicketDO::getId).collect(Collectors.toSet()));
    }

    @Test
    public void testGetTicketPage_pageParam() {
        // mock 数据
        TicketDO ticket1 = insertTicket("T202612260001", "工单一", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO ticket2 = insertTicket("T202612260002", "工单二", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO ticket3 = insertTicket("T202612260003", "工单三", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 准备参数
        TicketPageReqVO pageReqVO = new TicketPageReqVO();
        pageReqVO.setPageNo(1);
        pageReqVO.setPageSize(2);
        // 调用：第 1 页 2 条
        PageResult<TicketDO> page1 = ticketService.getTicketPage(pageReqVO);
        // 断言
        assertEquals(3L, page1.getTotal());
        assertEquals(2, page1.getList().size());
        // 调用：第 2 页 1 条
        pageReqVO.setPageNo(2);
        PageResult<TicketDO> page2 = ticketService.getTicketPage(pageReqVO);
        // 断言：两页不重叠，合起来是全部 3 条
        assertEquals(3L, page2.getTotal());
        assertEquals(1, page2.getList().size());
        Set<Long> allIds = new HashSet<>(Set.of(ticket1.getId(), ticket2.getId(), ticket3.getId()));
        Set<Long> pageIds = new HashSet<>();
        page1.getList().forEach(ticket -> pageIds.add(ticket.getId()));
        page2.getList().forEach(ticket -> pageIds.add(ticket.getId()));
        assertEquals(allIds, pageIds);
        assertEquals(3, pageIds.size());
    }

    // ========== updateTicketStatus ==========

    @Test
    public void testUpdateTicketStatus_success() {
        // mock 数据：新建状态
        TicketDO ticket = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 调用
        ticketService.updateTicketStatus(ticket.getId(), TicketStatusEnum.NEW, TicketStatusEnum.PROCESSING);
        // 断言
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticketMapper.selectById(ticket.getId()).getStatus());
    }

    @Test
    public void testUpdateTicketStatus_refreshAuditFields() {
        // mock 数据：新建状态；显式写入旧的 update_time / updater（非空，insertFill 不会覆盖）
        TicketDO ticket = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        LocalDateTime oldTime = LocalDateTime.of(2020, 1, 1, 0, 0);
        TicketDO updateObj = new TicketDO().setId(ticket.getId());
        updateObj.setUpdateTime(oldTime);
        updateObj.setUpdater("old");
        ticketMapper.updateById(updateObj);
        // mock 登录用户：DefaultDBFieldHandler.updateFill 只有在有登录用户时才填充 updater
        LoginUser loginUser = new LoginUser();
        loginUser.setId(77L);
        loginUser.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, Collections.emptyList()));
        try {
            // 调用：CAS 更新状态
            ticketService.updateTicketStatus(ticket.getId(), TicketStatusEnum.NEW, TicketStatusEnum.PROCESSING);
        } finally {
            SecurityContextHolder.clearContext();
        }
        // 断言：状态更新成功，且审计字段 update_time / updater 被刷新
        TicketDO updated = ticketMapper.selectById(ticket.getId());
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), updated.getStatus());
        assertEquals("77", updated.getUpdater());
        assertTrue(updated.getUpdateTime().isAfter(oldTime));
    }

    @Test
    public void testUpdateTicketStatus_notExists() {
        // 调用，并断言
        assertServiceException(() -> ticketService.updateTicketStatus(
                1L, TicketStatusEnum.NEW, TicketStatusEnum.PROCESSING), TICKET_NOT_EXISTS);
    }

    @Test
    public void testUpdateTicketStatus_fromMismatch() {
        // mock 数据：当前为新建状态
        TicketDO ticket = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 调用，并断言：CAS 失败（预期状态与实际不一致）
        assertServiceException(() -> ticketService.updateTicketStatus(
                ticket.getId(), TicketStatusEnum.ASSIGNED, TicketStatusEnum.PROCESSING), TICKET_STATUS_CHANGED);
        // 断言：状态未被修改
        assertEquals(TicketStatusEnum.NEW.getStatus(), ticketMapper.selectById(ticket.getId()).getStatus());
    }

    @Test
    public void testUpdateTicketStatus_sameStatus() {
        // mock 数据
        TicketDO ticket = insertTicket("T202612260001", "登录失败", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 调用，并断言：from 与 to 相同，拒绝空转
        assertServiceException(() -> ticketService.updateTicketStatus(
                ticket.getId(), TicketStatusEnum.NEW, TicketStatusEnum.NEW), TICKET_STATUS_INVALID);
    }

    // ========== acceptTicket ==========

    @Test
    public void testAcceptTicket_success() {
        // mock 数据：已分配 + 处理人 200
        TicketDO ticket = insertTicket("T202612260030", "登录失败", TicketStatusEnum.ASSIGNED, TicketPriorityEnum.LOW);
        ticket.setAssigneeId(200L);
        ticketMapper.updateById(new TicketDO().setId(ticket.getId()).setAssigneeId(200L));
        // 调用：处理人接单
        ticketService.acceptTicket(ticket.getId(), 200L);
        // 断言：1 → 2，写接单时间
        TicketDO accepted = ticketMapper.selectById(ticket.getId());
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), accepted.getStatus());
        assertNotNull(accepted.getAcceptedTime());
    }

    @Test
    public void testAcceptTicket_legacyTicketWithoutAssignee_allowed() {
        // 场景：分派功能上线前的历史工单（assignee_id 为空）不校验身份，保持向后兼容
        TicketDO ticket = insertTicket("T202612260031", "登录失败", TicketStatusEnum.ASSIGNED, TicketPriorityEnum.LOW);
        // 调用
        ticketService.acceptTicket(ticket.getId(), 200L);
        // 断言
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), ticketMapper.selectById(ticket.getId()).getStatus());
    }

    @Test
    public void testAcceptTicket_notAssignee() {
        // mock 数据：已分配 + 处理人 200
        TicketDO ticket = insertTicket("T202612260032", "登录失败", TicketStatusEnum.ASSIGNED, TicketPriorityEnum.LOW);
        ticketMapper.updateById(new TicketDO().setId(ticket.getId()).setAssigneeId(200L));
        // 调用，并断言：别人不能接单
        assertServiceException(() -> ticketService.acceptTicket(ticket.getId(), 300L), TICKET_NOT_ASSIGNEE);
        // 断言：状态与接单时间未被修改
        TicketDO after = ticketMapper.selectById(ticket.getId());
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), after.getStatus());
        assertNull(after.getAcceptedTime());
    }

    // ========== 工具方法 ==========

    private static TicketCreateReqVO buildCreateReqVO(String title) {
        return new TicketCreateReqVO().setTitle(title)
                .setContent("内容：" + title)
                .setPriority(TicketPriorityEnum.MEDIUM.getPriority());
    }

    private TicketDO insertTicket(String ticketNo, String title, TicketStatusEnum status, TicketPriorityEnum priority) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle(title)
                .setContent("内容：" + title).setStatus(status.getStatus())
                .setPriority(priority.getPriority()).setReporterId(1L)
                .setReporterDeptId(100L).setSlaStatus(0);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);
        return ticket;
    }

}
