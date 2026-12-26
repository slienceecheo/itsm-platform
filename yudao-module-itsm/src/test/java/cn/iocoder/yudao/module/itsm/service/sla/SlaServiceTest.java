package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.sla.vo.SlaRuleSaveReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.SlaRuleMapper;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import cn.iocoder.yudao.module.itsm.enums.SlaStatusEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertPojoEquals;
import static cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertServiceException;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.SLA_RULE_DUPLICATE;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.SLA_RULE_NOT_EXISTS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SlaServiceImpl} 的单元测试类
 *
 * 装配：H2 + 真实 Mapper（TicketMapper / SlaRuleMapper）+ 真实 SlaServiceImpl + 真实 SlaNotifyDispatcher；
 * 通知器（SlaNotifier）与 Redis 已通知标记（SlaNotifiedMarker）用 Mock 代替（BaseDbUnitTest 切片里没有 Redis）。
 */
@Import({SlaServiceImpl.class, SlaNotifyDispatcher.class})
public class SlaServiceTest extends BaseDbUnitTest {

    /**
     * 固定的扫描时间，避免测试依赖系统时钟
     */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 26, 12, 0);

    @Resource
    private SlaServiceImpl slaService;

    @Resource
    private SlaRuleMapper slaRuleMapper;

    @Resource
    private TicketMapper ticketMapper;

    @MockitoBean
    private SlaNotifier slaNotifier;

    @MockitoBean
    private SlaNotifiedMarker slaNotifiedMarker;

    @BeforeEach
    public void setUp() {
        // 默认：已通知标记写入成功（第一次通知）
        when(slaNotifiedMarker.markIfAbsent(anyLong(), any())).thenReturn(true);
    }

    // ========== scanOnce：三张工单（future / near / past） ==========

    @Test
    public void testScanOnce_futureNearPast() {
        // mock 数据：规则（分类 10 + 高优先级 → 时限 240 分钟，提前 30 分钟预警）
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO normal = insertTicket("T202612260001", TicketStatusEnum.PROCESSING,
                NOW.plusHours(2), SlaStatusEnum.NORMAL);
        TicketDO warning = insertTicket("T202612260002", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(10), SlaStatusEnum.NORMAL);
        TicketDO overdue = insertTicket("T202612260003", TicketStatusEnum.PROCESSING,
                NOW.minusMinutes(10), SlaStatusEnum.NORMAL);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言：正常不变 / 即将超时 1 / 已超时 2；处理条数 = 2
        assertEquals(2, processed);
        assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(normal.getId()).getSlaStatus());
        assertEquals(SlaStatusEnum.WARNING.getStatus(), ticketMapper.selectById(warning.getId()).getSlaStatus());
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(overdue.getId()).getSlaStatus());

        // 断言：通知（near → warning，past → overdue；normal 不通知）
        ArgumentCaptor<TicketDO> ticketCaptor = ArgumentCaptor.forClass(TicketDO.class);
        ArgumentCaptor<SlaNotifyLevelEnum> levelCaptor = ArgumentCaptor.forClass(SlaNotifyLevelEnum.class);
        verify(slaNotifier, times(2)).notify(ticketCaptor.capture(), levelCaptor.capture());
        List<TicketDO> notifiedTickets = ticketCaptor.getAllValues();
        List<SlaNotifyLevelEnum> levels = levelCaptor.getAllValues();
        // 先扫已超时、再扫即将超时：通知顺序为 overdue 在前、warning 在后
        assertEquals(overdue.getId(), notifiedTickets.get(0).getId());
        assertEquals(SlaNotifyLevelEnum.OVERDUE, levels.get(0));
        assertEquals(warning.getId(), notifiedTickets.get(1).getId());
        assertEquals(SlaNotifyLevelEnum.WARNING, levels.get(1));
        // 通知时携带的 slaStatus 是更新后的值
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), notifiedTickets.get(0).getSlaStatus());
        assertEquals(SlaStatusEnum.WARNING.getStatus(), notifiedTickets.get(1).getSlaStatus());
    }

    @Test
    public void testScanOnce_empty() {
        // 没有工单、没有规则
        assertEquals(0, slaService.scanOnce(NOW));
        verify(slaNotifier, never()).notify(any(), any());
    }

    // ========== scanOnce：排除待验收 / 已关闭 / 已解决 ==========

    @Test
    public void testScanOnce_excludePendingAcceptAndClosed() {
        // mock 数据：同一规则下，待验收（3）与已关闭（4）的工单即使已过期也不扫描（待验收暂停、关闭停表）
        insertRule(10L, TicketPriorityEnum.MEDIUM.getPriority(), 60, 15);
        TicketDO pendingAccept = insertTicket("T202612260010", TicketStatusEnum.PENDING_ACCEPT,
                NOW.minusHours(1), SlaStatusEnum.NORMAL);
        TicketDO closed = insertTicket("T202612260011", TicketStatusEnum.CLOSED,
                NOW.minusHours(1), SlaStatusEnum.NORMAL);
        // 即将超时窗口内的待验收 / 已关闭同样不处理
        TicketDO pendingAcceptNear = insertTicket("T202612260012", TicketStatusEnum.PENDING_ACCEPT,
                NOW.plusMinutes(5), SlaStatusEnum.NORMAL);
        TicketDO closedNear = insertTicket("T202612260013", TicketStatusEnum.CLOSED,
                NOW.plusMinutes(5), SlaStatusEnum.NORMAL);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言：全部保持 0 正常，没有通知
        assertEquals(0, processed);
        for (TicketDO ticket : List.of(pendingAccept, closed, pendingAcceptNear, closedNear)) {
            assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(ticket.getId()).getSlaStatus());
        }
        verify(slaNotifier, never()).notify(any(), any());
    }

    @Test
    public void testScanOnce_excludeResolvedTicket() {
        // 场景：按「解决」停表——resolved_time 非空（已解决）的工单不扫描，即使状态投影还没到 3/4
        insertRule(10L, TicketPriorityEnum.MEDIUM.getPriority(), 60, 15);
        TicketDO resolved = insertTicket("T202612260014", TicketStatusEnum.PROCESSING,
                NOW.minusHours(1), SlaStatusEnum.NORMAL);
        ticketMapper.updateById(new TicketDO().setId(resolved.getId()).setResolvedTime(NOW.minusMinutes(5)));

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(0, processed);
        assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(resolved.getId()).getSlaStatus());
        verify(slaNotifier, never()).notify(any(), any());
    }

    // ========== scanOnce：已标记过的工单不重复处理 / 不重复通知 ==========

    @Test
    public void testScanOnce_alreadyOverdue_notProcessedAgain() {
        // mock 数据：已经是「已超时」（2）且已过期 → 不再处理、不再通知
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO overdue = insertTicket("T202612260020", TicketStatusEnum.PROCESSING,
                NOW.minusHours(1), SlaStatusEnum.OVERDUE);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(0, processed);
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(overdue.getId()).getSlaStatus());
        verify(slaNotifier, never()).notify(any(), any());
        // 且没有去碰已通知标记（候选 SQL 已排除）
        verify(slaNotifiedMarker, never()).markIfAbsent(anyLong(), any());
    }

    @Test
    public void testScanOnce_alreadyWarning_notProcessedAgain() {
        // mock 数据：已经是「即将超时」（1），仍在预警窗口内 → 不重复处理
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO warning = insertTicket("T202612260021", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(10), SlaStatusEnum.WARNING);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(0, processed);
        assertEquals(SlaStatusEnum.WARNING.getStatus(), ticketMapper.selectById(warning.getId()).getSlaStatus());
        verify(slaNotifier, never()).notify(any(), any());
    }

    @Test
    public void testScanOnce_warningEscalatesToOverdue() {
        // 场景：先预警（1），之后到了截止时间还没解决 → 升级为已超时（2）并通知
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO warning = insertTicket("T202612260022", TicketStatusEnum.PROCESSING,
                NOW.minusMinutes(1), SlaStatusEnum.WARNING);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(1, processed);
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(warning.getId()).getSlaStatus());
        verify(slaNotifier).notify(any(TicketDO.class), eq(SlaNotifyLevelEnum.OVERDUE));
    }

    @Test
    public void testScanOnce_notifiedMarkerPreventsDuplicateNotify() {
        // 场景：sla_status 被重置回 0（如人工修数据），但 Redis「已通知」标记还在 → 状态照常更新，通知跳过
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO overdue = insertTicket("T202612260023", TicketStatusEnum.PROCESSING,
                NOW.minusMinutes(10), SlaStatusEnum.NORMAL);
        when(slaNotifiedMarker.markIfAbsent(overdue.getId(), SlaNotifyLevelEnum.OVERDUE)).thenReturn(false);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言：状态更新了，但通知没有发
        assertEquals(1, processed);
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(overdue.getId()).getSlaStatus());
        verify(slaNotifier, never()).notify(any(), any());
    }

    @Test
    public void testScanOnce_notifierThrows_statusStillUpdated() {
        // 场景：通知器抛异常（例如站内信模板缺失 / Redis 不可用）→ SLA 状态已落库，不影响扫描继续
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO overdue = insertTicket("T202612260024", TicketStatusEnum.PROCESSING,
                NOW.minusMinutes(10), SlaStatusEnum.NORMAL);
        TicketDO warning = insertTicket("T202612260025", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(5), SlaStatusEnum.NORMAL);
        org.mockito.Mockito.doThrow(new RuntimeException("模板不存在"))
                .when(slaNotifier).notify(any(), eq(SlaNotifyLevelEnum.OVERDUE));

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言：两条状态都更新成功
        assertEquals(2, processed);
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(overdue.getId()).getSlaStatus());
        assertEquals(SlaStatusEnum.WARNING.getStatus(), ticketMapper.selectById(warning.getId()).getSlaStatus());
        verify(slaNotifier).notify(any(TicketDO.class), eq(SlaNotifyLevelEnum.OVERDUE));
        verify(slaNotifier).notify(any(TicketDO.class), eq(SlaNotifyLevelEnum.WARNING));
    }

    // ========== scanOnce：规则匹配与预警窗口 ==========

    @Test
    public void testScanOnce_noMatchingRule_notWarnedButStillOverdue() {
        // 场景：工单分类没有匹配的 SLA 规则 → 不预警（不知道该提前多久）；但已过期仍按超时处理
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO noRuleNear = insertTicket("T202612260030", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(5), SlaStatusEnum.NORMAL, 99L, TicketPriorityEnum.HIGH.getPriority());
        TicketDO noRulePast = insertTicket("T202612260031", TicketStatusEnum.PROCESSING,
                NOW.minusMinutes(5), SlaStatusEnum.NORMAL, 99L, TicketPriorityEnum.HIGH.getPriority());

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言：无规则的不预警；已超时的照样标 2
        assertEquals(1, processed);
        assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(noRuleNear.getId()).getSlaStatus());
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(noRulePast.getId()).getSlaStatus());
        verify(slaNotifier, times(1)).notify(any(TicketDO.class), eq(SlaNotifyLevelEnum.OVERDUE));
    }

    @Test
    public void testScanOnce_warnWindowPerRule() {
        // 场景：两条规则预警提前量不同——分类 10 提前 60 分钟，分类 20 提前 10 分钟；
        // 两张工单都在 45 分钟后到期：分类 10 的进预警，分类 20 的还不该预警
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 60);
        insertRule(20L, TicketPriorityEnum.HIGH.getPriority(), 240, 10);
        TicketDO wideWarn = insertTicket("T202612260032", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(45), SlaStatusEnum.NORMAL, 10L, TicketPriorityEnum.HIGH.getPriority());
        TicketDO narrowWarn = insertTicket("T202612260033", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(45), SlaStatusEnum.NORMAL, 20L, TicketPriorityEnum.HIGH.getPriority());

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(1, processed);
        assertEquals(SlaStatusEnum.WARNING.getStatus(), ticketMapper.selectById(wideWarn.getId()).getSlaStatus());
        assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(narrowWarn.getId()).getSlaStatus());
        verify(slaNotifier, times(1)).notify(any(TicketDO.class), eq(SlaNotifyLevelEnum.WARNING));
    }

    @Test
    public void testScanOnce_boundaries() {
        // 场景：边界值
        // 1. sla_due_time == now：不算超时（< now 才是超时），落在预警窗口 [now, now+warn] 内 → 即将超时
        // 2. sla_due_time == now + warn：预警窗口闭区间 → 即将超时
        // 3. sla_due_time == now + warn + 1ms：刚出预警窗口 → 正常
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO dueEqualsNow = insertTicket("T202612260034", TicketStatusEnum.PROCESSING,
                NOW, SlaStatusEnum.NORMAL);
        TicketDO dueEqualsWarnEnd = insertTicket("T202612260035", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(30), SlaStatusEnum.NORMAL);
        TicketDO justOutsideWarn = insertTicket("T202612260036", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(30).plusSeconds(1), SlaStatusEnum.NORMAL);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(2, processed);
        assertEquals(SlaStatusEnum.WARNING.getStatus(), ticketMapper.selectById(dueEqualsNow.getId()).getSlaStatus());
        assertEquals(SlaStatusEnum.WARNING.getStatus(), ticketMapper.selectById(dueEqualsWarnEnd.getId()).getSlaStatus());
        assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(justOutsideWarn.getId()).getSlaStatus());
    }

    @Test
    public void testScanOnce_ruleWithZeroWarnNoWarning() {
        // 场景：规则预警提前量为 0 → 不产生「即将超时」，到期直接「已超时」
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 0);
        TicketDO near = insertTicket("T202612260037", TicketStatusEnum.PROCESSING,
                NOW.plusMinutes(1), SlaStatusEnum.NORMAL);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(0, processed);
        assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(near.getId()).getSlaStatus());
    }

    // ========== scanOnce：分批（LIMIT） ==========

    @Test
    public void testScanOnce_batchLimit() {
        // 场景：每批 2 条，5 条已超时工单 → 游标翻页 3 批全部处理完
        ReflectionTestUtils.setField(slaService, "scanBatchSize", 2);
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            TicketDO ticket = insertTicket("T20261226004" + i, TicketStatusEnum.PROCESSING,
                    NOW.minusMinutes(10 + i), SlaStatusEnum.NORMAL);
            ids.add(ticket.getId());
        }

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言：5 条全部标记为已超时，且各通知一次
        assertEquals(5, processed);
        for (Long id : ids) {
            assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(id).getSlaStatus());
        }
        verify(slaNotifier, times(5)).notify(any(TicketDO.class), eq(SlaNotifyLevelEnum.OVERDUE));
    }

    @Test
    public void testScanOnce_batchLimit_warning() {
        // 场景：预警也分批——每批 1 条，3 条即将超时工单全部处理
        ReflectionTestUtils.setField(slaService, "scanBatchSize", 1);
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TicketDO ticket = insertTicket("T20261226005" + i, TicketStatusEnum.PROCESSING,
                    NOW.plusMinutes(5 + i), SlaStatusEnum.NORMAL);
            ids.add(ticket.getId());
        }

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(3, processed);
        for (Long id : ids) {
            assertEquals(SlaStatusEnum.WARNING.getStatus(), ticketMapper.selectById(id).getSlaStatus());
        }
        verify(slaNotifier, times(3)).notify(any(TicketDO.class), eq(SlaNotifyLevelEnum.WARNING));
    }

    @Test
    public void testScanOnce_nowNull_usesCurrentTime() {
        // 场景：now 传 null 时取当前时间（Job 调用路径）；已过期的工单会被标记
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO overdue = insertTicket("T202612260060", TicketStatusEnum.PROCESSING,
                LocalDateTime.now().minusMinutes(5), SlaStatusEnum.NORMAL);

        // 调用
        int processed = slaService.scanOnce(null);

        // 断言
        assertEquals(1, processed);
        assertEquals(SlaStatusEnum.OVERDUE.getStatus(), ticketMapper.selectById(overdue.getId()).getSlaStatus());
    }

    @Test
    public void testScanOnce_ticketWithoutDueTime_ignored() {
        // 场景：没有 SLA 截止时间的工单（建单时无匹配规则）不参与扫描
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        TicketDO noSla = insertTicket("T202612260061", TicketStatusEnum.PROCESSING,
                null, SlaStatusEnum.NORMAL);

        // 调用
        assertEquals(0, slaService.scanOnce(NOW));
        assertEquals(SlaStatusEnum.NORMAL.getStatus(), ticketMapper.selectById(noSla.getId()).getSlaStatus());
    }

    // ========== calculateSlaDueTime / getRule ==========

    @Test
    public void testCalculateSlaDueTime_matched() {
        // mock 数据：分类 10 + 高优先级 → 240 分钟
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        LocalDateTime baseTime = LocalDateTime.of(2026, 12, 26, 9, 0);
        // 调用 + 断言
        assertEquals(baseTime.plusMinutes(240),
                slaService.calculateSlaDueTime(10L, TicketPriorityEnum.HIGH.getPriority(), baseTime));
    }

    @Test
    public void testCalculateSlaDueTime_noRule() {
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        LocalDateTime baseTime = NOW;
        // 优先级不匹配
        assertNull(slaService.calculateSlaDueTime(10L, TicketPriorityEnum.LOW.getPriority(), baseTime));
        // 分类不匹配
        assertNull(slaService.calculateSlaDueTime(99L, TicketPriorityEnum.HIGH.getPriority(), baseTime));
        // 分类 / 优先级为空
        assertNull(slaService.calculateSlaDueTime(null, TicketPriorityEnum.HIGH.getPriority(), baseTime));
        assertNull(slaService.calculateSlaDueTime(10L, null, baseTime));
        // 起算时间为空
        assertNull(slaService.calculateSlaDueTime(10L, TicketPriorityEnum.HIGH.getPriority(), null));
    }

    @Test
    public void testGetRule_success() {
        SlaRuleDO rule = insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        SlaRuleDO result = slaService.getRule(10L, TicketPriorityEnum.HIGH.getPriority());
        assertEquals(rule.getId(), result.getId());
        assertEquals(240, result.getDurationMinutes());
        assertEquals(30, result.getWarnMinutesBefore());
    }

    @Test
    public void testGetRule_notMatched() {
        assertNull(slaService.getRule(10L, TicketPriorityEnum.HIGH.getPriority()));
        assertNull(slaService.getRule(null, TicketPriorityEnum.HIGH.getPriority()));
    }

    // ========== SLA 规则 CRUD ==========

    @Test
    public void testCreateSlaRule_success() {
        // 准备参数
        SlaRuleSaveReqVO reqVO = new SlaRuleSaveReqVO().setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setDurationMinutes(240).setWarnMinutesBefore(30);
        // 调用
        Long id = slaService.createSlaRule(reqVO);
        // 断言
        SlaRuleDO rule = slaRuleMapper.selectById(id);
        assertEquals(10L, rule.getCategoryId());
        assertEquals(TicketPriorityEnum.HIGH.getPriority(), rule.getPriority());
        assertEquals(240, rule.getDurationMinutes());
        assertEquals(30, rule.getWarnMinutesBefore());
    }

    @Test
    public void testCreateSlaRule_duplicate() {
        // mock 数据：已存在 分类 10 + 高优先级
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        // 准备参数：相同 (categoryId, priority)
        SlaRuleSaveReqVO reqVO = new SlaRuleSaveReqVO().setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setDurationMinutes(120).setWarnMinutesBefore(10);
        // 调用，并断言
        assertServiceException(() -> slaService.createSlaRule(reqVO), SLA_RULE_DUPLICATE);
        assertEquals(1L, slaRuleMapper.selectCount());
    }

    @Test
    public void testUpdateSlaRule_success() {
        // mock 数据
        SlaRuleDO rule = insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        // 准备参数：改时限与提前量，分类/优先级不变
        SlaRuleSaveReqVO reqVO = new SlaRuleSaveReqVO().setId(rule.getId()).setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setDurationMinutes(120).setWarnMinutesBefore(15);
        // 调用
        slaService.updateSlaRule(reqVO);
        // 断言
        SlaRuleDO updated = slaRuleMapper.selectById(rule.getId());
        assertEquals(120, updated.getDurationMinutes());
        assertEquals(15, updated.getWarnMinutesBefore());
    }

    @Test
    public void testUpdateSlaRule_changeKeyToExisting_duplicate() {
        // mock 数据：两条规则
        insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        SlaRuleDO other = insertRule(10L, TicketPriorityEnum.LOW.getPriority(), 480, 60);
        // 准备参数：把 other 改成与第一条相同的 (10, HIGH)
        SlaRuleSaveReqVO reqVO = new SlaRuleSaveReqVO().setId(other.getId()).setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setDurationMinutes(120).setWarnMinutesBefore(15);
        // 调用，并断言
        assertServiceException(() -> slaService.updateSlaRule(reqVO), SLA_RULE_DUPLICATE);
        // 断言：未修改
        assertEquals(TicketPriorityEnum.LOW.getPriority(), slaRuleMapper.selectById(other.getId()).getPriority());
    }

    @Test
    public void testUpdateSlaRule_notExists() {
        SlaRuleSaveReqVO reqVO = new SlaRuleSaveReqVO().setId(999L).setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setDurationMinutes(120).setWarnMinutesBefore(15);
        assertServiceException(() -> slaService.updateSlaRule(reqVO), SLA_RULE_NOT_EXISTS);
    }

    @Test
    public void testDeleteSlaRule_success() {
        SlaRuleDO rule = insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        // 调用
        slaService.deleteSlaRule(rule.getId());
        // 断言：逻辑删除
        assertNull(slaRuleMapper.selectById(rule.getId()));
        assertNull(slaService.getRule(10L, TicketPriorityEnum.HIGH.getPriority()));
        // 断言：删除后同一 (categoryId, priority) 可以重新创建
        Long newId = slaService.createSlaRule(new SlaRuleSaveReqVO().setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setDurationMinutes(60).setWarnMinutesBefore(5));
        assertTrue(newId != null);
    }

    @Test
    public void testDeleteSlaRule_notExists() {
        assertServiceException(() -> slaService.deleteSlaRule(999L), SLA_RULE_NOT_EXISTS);
    }

    @Test
    public void testGetSlaRule_successAndNotExists() {
        SlaRuleDO rule = insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        assertPojoEquals(rule, slaService.getSlaRule(rule.getId()), "createTime", "updateTime", "deleted");
        assertNull(slaService.getSlaRule(999L));
    }

    @Test
    public void testGetSlaRuleList() {
        SlaRuleDO rule1 = insertRule(10L, TicketPriorityEnum.HIGH.getPriority(), 240, 30);
        SlaRuleDO rule2 = insertRule(10L, TicketPriorityEnum.LOW.getPriority(), 480, 60);
        List<SlaRuleDO> list = slaService.getSlaRuleList();
        assertEquals(2, list.size());
        // 按编号升序
        assertEquals(rule1.getId(), list.get(0).getId());
        assertEquals(rule2.getId(), list.get(1).getId());
    }

    // ========== 工具方法 ==========

    private SlaRuleDO insertRule(Long categoryId, Integer priority, Integer durationMinutes, Integer warnMinutesBefore) {
        SlaRuleDO rule = new SlaRuleDO().setCategoryId(categoryId).setPriority(priority)
                .setDurationMinutes(durationMinutes).setWarnMinutesBefore(warnMinutesBefore);
        rule.setTenantId(1L);
        slaRuleMapper.insert(rule);
        return rule;
    }

    private TicketDO insertTicket(String ticketNo, TicketStatusEnum status, LocalDateTime slaDueTime,
                                  SlaStatusEnum slaStatus) {
        return insertTicket(ticketNo, status, slaDueTime, slaStatus, 10L, TicketPriorityEnum.HIGH.getPriority());
    }

    private TicketDO insertTicket(String ticketNo, TicketStatusEnum status, LocalDateTime slaDueTime,
                                  SlaStatusEnum slaStatus, Long categoryId, Integer priority) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle("工单 " + ticketNo)
                .setContent("内容：" + ticketNo).setCategoryId(categoryId).setPriority(priority)
                .setStatus(status.getStatus()).setReporterId(1L).setReporterDeptId(100L)
                .setAssigneeId(200L).setSlaDueTime(slaDueTime).setSlaStatus(slaStatus.getStatus());
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);
        return ticket;
    }

}
