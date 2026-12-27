package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.bpm.service.task.BpmProcessInstanceUpdateService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskQueryService;
import cn.iocoder.yudao.module.bpm.service.task.BpmTaskUpdateService;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketServiceImpl#createTicket} 的并发工单号重试 + 创建时忽略 assigneeId 的单元测试
 *
 * 用纯 Mockito 而不是 {@code BaseDbUnitTest}：{@code BaseDbUnitTest} 里的 {@code TicketMapper} 是真实 MyBatis 代理，
 * 无法对默认方法 {@code selectListLimitN} / {@code insert} 做 stub；真实 H2 的唯一键约束由
 * {@code TicketMapperTest#testInsert_duplicateTicketNo} 覆盖。
 */
public class TicketCreateRetryTest extends BaseMockitoUnitTest {

    private static final DateTimeFormatter TICKET_NO_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String PREFIX = "T" + LocalDate.now().format(TICKET_NO_DATE_FORMATTER);

    @Mock
    private TicketMapper ticketMapper;
    @Mock
    private TicketFlowService ticketFlowService;
    @Mock
    private BpmTaskQueryService bpmTaskQueryService;
    @Mock
    private BpmTaskUpdateService bpmTaskUpdateService;
    @Mock
    private BpmProcessInstanceUpdateService bpmProcessInstanceUpdateService;
    @Mock
    private AdminUserApi adminUserApi;
    @Mock
    private SlaService slaService;

    private TicketServiceImpl ticketService;

    @BeforeEach
    public void setUp() {
        ticketService = new TicketServiceImpl();
        ReflectionTestUtils.setField(ticketService, "ticketMapper", ticketMapper);
        ReflectionTestUtils.setField(ticketService, "ticketFlowService", ticketFlowService);
        ReflectionTestUtils.setField(ticketService, "bpmTaskQueryService", bpmTaskQueryService);
        ReflectionTestUtils.setField(ticketService, "bpmTaskUpdateService", bpmTaskUpdateService);
        ReflectionTestUtils.setField(ticketService, "bpmProcessInstanceUpdateService", bpmProcessInstanceUpdateService);
        ReflectionTestUtils.setField(ticketService, "adminUserApi", adminUserApi);
        ReflectionTestUtils.setField(ticketService, "slaService", slaService);
    }

    @Test
    public void testCreateTicket_ticketNoRetryOnDuplicateKey() {
        // 场景：并发创建撞 uk_ticket_no → 重新生成工单号重试，流程只启动一次
        when(ticketMapper.selectListLimitN(any(), eq(1)))
                .thenReturn(Collections.emptyList())
                .thenReturn(Collections.singletonList(new TicketDO().setId(1L).setTicketNo(PREFIX + "0001")));
        List<String> attemptedTicketNos = new ArrayList<>();
        doAnswer(invocation -> {
            TicketDO ticket = invocation.getArgument(0);
            attemptedTicketNos.add(ticket.getTicketNo());
            if (attemptedTicketNos.size() == 1) {
                // 真实 MyBatis-Plus insert 冲突时会把 id 回填到实体；这里一并模拟，验证重试前被清掉
                ticket.setId(999L);
                throw new DuplicateKeyException("Duplicate entry '" + ticket.getTicketNo() + "' for key 'uk_ticket_no'");
            }
            ticket.setId(100L);
            return 1;
        }).when(ticketMapper).insert(any(TicketDO.class));
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-retry");
        when(ticketMapper.updateById(any(TicketDO.class))).thenReturn(1);

        // 调用
        Long id = ticketService.createTicket(1L, 100L, buildCreateReqVO("并发创建"));

        // 断言：第一次 T...0001 冲突，第二次重新取号得到 T...0002 并插入成功，id 用新值而不是脏的 999
        assertEquals(100L, id);
        assertEquals(List.of(PREFIX + "0001", PREFIX + "0002"), attemptedTicketNos);
        // 断言：流程实例只在插入成功后启动一次（重试不会重复启动流程）
        verify(ticketFlowService, times(1)).startFlow(any());
        verify(slaService, times(1)).calculateSlaDueTime(any(), any(), any());
    }

    @Test
    public void testCreateTicket_ticketNoRetryExhausted_rethrows() {
        // 场景：连续 3 次都撞 uk_ticket_no → 重抛 DuplicateKeyException，不启动流程
        when(ticketMapper.selectListLimitN(any(), eq(1))).thenReturn(Collections.emptyList());
        doThrow(new DuplicateKeyException("Duplicate entry for key 'uk_ticket_no'"))
                .when(ticketMapper).insert(any(TicketDO.class));

        // 调用 + 断言
        assertThrows(DuplicateKeyException.class,
                () -> ticketService.createTicket(1L, 100L, buildCreateReqVO("一直冲突")));
        verify(ticketMapper, times(TicketServiceImpl.TICKET_NO_INSERT_MAX_ATTEMPTS)).insert(any(TicketDO.class));
        verify(ticketFlowService, never()).startFlow(any());
    }

    @Test
    public void testCreateTicket_assigneeIdFromRequestIgnored() {
        // 场景：请求里带了 assigneeId，创建时必须被忽略（不落库）
        when(ticketMapper.selectListLimitN(any(), eq(1))).thenReturn(Collections.emptyList());
        List<TicketDO> inserted = new ArrayList<>();
        doAnswer(invocation -> {
            TicketDO ticket = invocation.getArgument(0);
            inserted.add(ticket);
            ticket.setId(101L);
            return 1;
        }).when(ticketMapper).insert(any(TicketDO.class));
        when(ticketFlowService.startFlow(any())).thenReturn("process-instance-assignee");

        // 调用
        Long id = ticketService.createTicket(1L, 100L, buildCreateReqVO("带处理人").setAssigneeId(999L));

        // 断言：插入的工单 assignee_id 为 null
        assertEquals(101L, id);
        assertEquals(1, inserted.size());
        assertNull(inserted.get(0).getAssigneeId());
    }

    private static TicketCreateReqVO buildCreateReqVO(String title) {
        return new TicketCreateReqVO().setTitle(title)
                .setContent("内容：" + title)
                .setPriority(TicketPriorityEnum.MEDIUM.getPriority());
    }

    @Test
    public void testCreateTicket_isolationIsReadCommitted() throws Exception {
        // 契约测试：重试能否读到并发事务刚提交的工单号，完全取决于这个隔离级别。
        // MySQL 默认 REPEATABLE_READ 下事务读视图在首次一致性读时固定，重试的普通 SELECT 看不到新提交的行，
        // 重试会空转；一旦有人把隔离级别改回默认（或删掉该属性），本测试失败，提示这条链路已被破坏。
        Transactional transactional = TicketServiceImpl.class
                .getMethod("createTicket", Long.class, Long.class, TicketCreateReqVO.class)
                .getAnnotation(Transactional.class);
        assertNotNull(transactional, "createTicket 必须标注 @Transactional");
        assertEquals(Isolation.READ_COMMITTED, transactional.isolation(),
                "createTicket 必须是 READ_COMMITTED，否则 ticketNo 冲突重试在 MySQL 默认隔离级别下无效");
    }

}
