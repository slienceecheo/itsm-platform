package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;

import static cn.iocoder.yudao.framework.test.core.util.AssertUtils.assertPojoEquals;
import static cn.iocoder.yudao.framework.test.core.util.RandomUtils.randomPojo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TicketMapper} 的单元测试类
 */
public class TicketMapperTest extends BaseDbUnitTest {

    @Resource
    private TicketMapper ticketMapper;

    @Test
    public void testInsertAndSelectByTicketNo() {
        // 准备参数
        TicketDO ticket = randomPojo(TicketDO.class, o -> o.setId(null)
                .setTicketNo("T202612260001")
                .setStatus(TicketStatusEnum.NEW.getStatus())
                .setPriority(1)
                .setSlaStatus(0)
                .setTenantId(1L));
        // 调用：插入
        ticketMapper.insert(ticket);
        assertNotNull(ticket.getId());

        // 调用：按 ticketNo 查询
        TicketDO result = ticketMapper.selectByTicketNo("T202612260001");
        // 断言：全部字段一致
        assertNotNull(result);
        assertPojoEquals(ticket, result);
        assertEquals("T202612260001", result.getTicketNo());
        assertEquals(TicketStatusEnum.NEW.getStatus(), result.getStatus());
    }

    @Test
    public void testSelectByTicketNo_notExists() {
        // 调用，并断言
        assertNull(ticketMapper.selectByTicketNo("T_NOT_EXISTS"));
    }

    @Test
    public void testSelectByProcessInstanceId() {
        // mock 数据：一张有流程实例的工单 + 一张没有的
        TicketDO ticket = buildTicket("T202612260010");
        ticket.setProcessInstanceId("process-instance-10");
        ticketMapper.insert(ticket);
        ticketMapper.insert(buildTicket("T202612260011"));
        // 调用
        TicketDO result = ticketMapper.selectByProcessInstanceId("process-instance-10");
        // 断言
        assertNotNull(result);
        assertEquals(ticket.getId(), result.getId());
        assertNull(ticketMapper.selectByProcessInstanceId("process-instance-not-exists"));
    }

    @Test
    public void testUpdateStatusIfNotEqual() {
        // mock 数据：NEW
        TicketDO ticket = buildTicket("T202612260012");
        ticketMapper.insert(ticket);
        // 调用：NEW → ASSIGNED，命中 1 行
        assertEquals(1, ticketMapper.updateStatusIfNotEqual(ticket.getId(), TicketStatusEnum.ASSIGNED.getStatus()));
        assertEquals(TicketStatusEnum.ASSIGNED.getStatus(), ticketMapper.selectById(ticket.getId()).getStatus());
        // 调用：再更新到 ASSIGNED，幂等，命中 0 行
        assertEquals(0, ticketMapper.updateStatusIfNotEqual(ticket.getId(), TicketStatusEnum.ASSIGNED.getStatus()));
        // 调用：不存在的工单 → 0 行
        assertEquals(0, ticketMapper.updateStatusIfNotEqual(999999L, TicketStatusEnum.CLOSED.getStatus()));
    }

    @Test
    public void testAccept() {
        // mock 数据：ASSIGNED
        TicketDO ticket = buildTicket("T202612260013");
        ticket.setStatus(TicketStatusEnum.ASSIGNED.getStatus());
        ticketMapper.insert(ticket);
        LocalDateTime acceptedTime = LocalDateTime.of(2026, 12, 26, 10, 0);
        // 调用：ASSIGNED → PROCESSING，写接单时间
        assertEquals(1, ticketMapper.accept(ticket.getId(), acceptedTime));
        TicketDO accepted = ticketMapper.selectById(ticket.getId());
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), accepted.getStatus());
        assertEquals(acceptedTime, accepted.getAcceptedTime());
        // 调用：已处理中，CAS 失败
        assertEquals(0, ticketMapper.accept(ticket.getId(), acceptedTime.plusHours(1)));
        assertEquals(acceptedTime, ticketMapper.selectById(ticket.getId()).getAcceptedTime());
        // 调用：NEW 状态不能接单
        TicketDO newTicket = buildTicket("T202612260014");
        newTicket.setStatus(TicketStatusEnum.NEW.getStatus());
        ticketMapper.insert(newTicket);
        assertEquals(0, ticketMapper.accept(newTicket.getId(), acceptedTime));
    }

    @Test
    public void testClose() {
        // mock 数据：PROCESSING
        TicketDO ticket = buildTicket("T202612260015");
        ticket.setStatus(TicketStatusEnum.PROCESSING.getStatus());
        ticketMapper.insert(ticket);
        LocalDateTime closedTime = LocalDateTime.of(2026, 12, 26, 12, 0);
        // 调用：→ CLOSED，写关闭时间
        assertEquals(1, ticketMapper.close(ticket.getId(), closedTime));
        TicketDO closed = ticketMapper.selectById(ticket.getId());
        assertEquals(TicketStatusEnum.CLOSED.getStatus(), closed.getStatus());
        assertEquals(closedTime, closed.getClosedTime());
        // 调用：已关闭，幂等（不覆盖 closedTime）
        assertEquals(0, ticketMapper.close(ticket.getId(), closedTime.plusHours(1)));
        assertEquals(closedTime, ticketMapper.selectById(ticket.getId()).getClosedTime());
    }

    @Test
    public void testAssign() {
        // mock 数据：已分配 + 已接单的旧处理人
        TicketDO ticket = buildTicket("T202612260016");
        ticket.setStatus(TicketStatusEnum.ASSIGNED.getStatus());
        ticket.setAssigneeId(100L);
        ticket.setAcceptedTime(LocalDateTime.of(2026, 12, 26, 9, 0));
        ticketMapper.insert(ticket);
        // 调用：重新分派给 200
        assertEquals(1, ticketMapper.assign(ticket.getId(), 200L));
        TicketDO assigned = ticketMapper.selectById(ticket.getId());
        assertEquals(200L, assigned.getAssigneeId());
        // 断言：接单时间被清空（重新分派后需要重新接单）
        assertNull(assigned.getAcceptedTime());
        // 调用：已关闭的工单不能被改写（终态保护）
        ticket.setStatus(TicketStatusEnum.CLOSED.getStatus());
        ticketMapper.updateById(new TicketDO().setId(ticket.getId()).setStatus(TicketStatusEnum.CLOSED.getStatus()));
        assertEquals(0, ticketMapper.assign(ticket.getId(), 300L));
        assertEquals(200L, ticketMapper.selectById(ticket.getId()).getAssigneeId());
    }

    @Test
    public void testClearAssignee() {
        // mock 数据：处理中，有处理人与接单时间
        TicketDO ticket = buildTicket("T202612260017");
        ticket.setStatus(TicketStatusEnum.PROCESSING.getStatus());
        ticket.setAssigneeId(100L);
        ticket.setAcceptedTime(LocalDateTime.of(2026, 12, 26, 9, 0));
        ticketMapper.insert(ticket);
        // 调用
        assertEquals(1, ticketMapper.clearAssignee(ticket.getId()));
        TicketDO cleared = ticketMapper.selectById(ticket.getId());
        assertNull(cleared.getAssigneeId());
        assertNull(cleared.getAcceptedTime());
        // 断言：状态不变（状态由流程投影负责）
        assertEquals(TicketStatusEnum.PROCESSING.getStatus(), cleared.getStatus());
    }

    @Test
    public void testResolve() {
        // mock 数据：待验收
        TicketDO ticket = buildTicket("T202612260018");
        ticket.setStatus(TicketStatusEnum.PENDING_ACCEPT.getStatus());
        ticketMapper.insert(ticket);
        LocalDateTime resolvedTime = LocalDateTime.of(2026, 12, 26, 11, 0);
        // 调用：待验收 → 写解决时间
        assertEquals(1, ticketMapper.resolve(ticket.getId(), resolvedTime));
        assertEquals(resolvedTime, ticketMapper.selectById(ticket.getId()).getResolvedTime());
        // 调用：非「待验收」状态不写（避免误写）
        TicketDO processing = buildTicket("T202612260019");
        processing.setStatus(TicketStatusEnum.PROCESSING.getStatus());
        ticketMapper.insert(processing);
        assertEquals(0, ticketMapper.resolve(processing.getId(), resolvedTime));
        assertNull(ticketMapper.selectById(processing.getId()).getResolvedTime());
    }

    @Test
    public void testClearResolvedTime() {
        // mock 数据：处理中（验收驳回后的投影状态），残留解决时间
        TicketDO ticket = buildTicket("T202612260020");
        ticket.setStatus(TicketStatusEnum.PROCESSING.getStatus());
        ticketMapper.insert(ticket);
        ticketMapper.resolve(ticket.getId(), LocalDateTime.now()); // 状态不对，写不进去
        ticketMapper.updateById(new TicketDO().setId(ticket.getId())
                .setResolvedTime(LocalDateTime.of(2026, 12, 26, 11, 0)));
        // 调用
        assertEquals(1, ticketMapper.clearResolvedTime(ticket.getId()));
        assertNull(ticketMapper.selectById(ticket.getId()).getResolvedTime());
        // 调用：幂等（已为空，命中 1 行也无副作用）
        assertEquals(1, ticketMapper.clearResolvedTime(ticket.getId()));
        assertNull(ticketMapper.selectById(ticket.getId()).getResolvedTime());
    }

    @Test
    public void testInsert_duplicateTicketNo() {
        // 准备参数：两条相同 ticketNo 的工单
        ticketMapper.insert(buildTicket("T202612260002"));
        // 调用，并断言：uk_ticket_no 唯一索引生效
        assertThrows(DuplicateKeyException.class, () -> ticketMapper.insert(buildTicket("T202612260002")));
    }

    // ========== SLA 扫描相关（Task 6） ==========

    @Test
    public void testMarkSlaWarning_cas() {
        // mock 数据：正常 + 即将到期
        TicketDO ticket = buildTicket("T202612260070");
        ticket.setSlaDueTime(LocalDateTime.of(2026, 12, 26, 12, 10));
        ticket.setSlaStatus(0);
        ticketMapper.insert(ticket);
        // 调用：0 → 1 成功
        assertEquals(1, ticketMapper.markSlaWarning(ticket.getId()));
        assertEquals(1, ticketMapper.selectById(ticket.getId()).getSlaStatus());
        // 调用：已经是 1，CAS 失败（不重复更新）
        assertEquals(0, ticketMapper.markSlaWarning(ticket.getId()));
    }

    @Test
    public void testMarkSlaWarning_excludesPendingAcceptAndClosed() {
        // 场景：待验收 / 已关闭 / 已解决 / 已超时 的工单都不能被标记为「即将超时」
        for (TicketStatusEnum status : new TicketStatusEnum[]{TicketStatusEnum.PENDING_ACCEPT, TicketStatusEnum.CLOSED}) {
            TicketDO ticket = buildTicket("T20261226007" + status.getStatus());
            ticket.setStatus(status.getStatus());
            ticket.setSlaStatus(0);
            ticketMapper.insert(ticket);
            assertEquals(0, ticketMapper.markSlaWarning(ticket.getId()));
            assertEquals(0, ticketMapper.selectById(ticket.getId()).getSlaStatus());
        }
        TicketDO resolved = buildTicket("T202612260078");
        resolved.setSlaStatus(0);
        ticketMapper.insert(resolved);
        ticketMapper.updateById(new TicketDO().setId(resolved.getId()).setResolvedTime(LocalDateTime.now()));
        assertEquals(0, ticketMapper.markSlaWarning(resolved.getId()));
        // 已超时（2）不能再降级为「即将超时」（1）
        TicketDO overdue = buildTicket("T202612260075");
        overdue.setSlaStatus(2);
        ticketMapper.insert(overdue);
        assertEquals(0, ticketMapper.markSlaWarning(overdue.getId()));
        assertEquals(2, ticketMapper.selectById(overdue.getId()).getSlaStatus());
    }

    @Test
    public void testMarkSlaOverdue_cas() {
        // 场景：正常（0）和即将超时（1）都可以升级为已超时（2）
        TicketDO normal = buildTicket("T202612260076");
        normal.setSlaStatus(0);
        ticketMapper.insert(normal);
        assertEquals(1, ticketMapper.markSlaOverdue(normal.getId()));
        assertEquals(2, ticketMapper.selectById(normal.getId()).getSlaStatus());
        TicketDO warning = buildTicket("T202612260077");
        warning.setSlaStatus(1);
        ticketMapper.insert(warning);
        assertEquals(1, ticketMapper.markSlaOverdue(warning.getId()));
        assertEquals(2, ticketMapper.selectById(warning.getId()).getSlaStatus());
        // 已经是已超时（2）→ CAS 失败
        assertEquals(0, ticketMapper.markSlaOverdue(warning.getId()));
        // 待验收 / 已关闭 → 不标记
        TicketDO pendingAccept = buildTicket("T202612260078");
        pendingAccept.setStatus(TicketStatusEnum.PENDING_ACCEPT.getStatus());
        pendingAccept.setSlaStatus(0);
        ticketMapper.insert(pendingAccept);
        assertEquals(0, ticketMapper.markSlaOverdue(pendingAccept.getId()));
        TicketDO closed = buildTicket("T202612260079");
        closed.setStatus(TicketStatusEnum.CLOSED.getStatus());
        closed.setSlaStatus(0);
        ticketMapper.insert(closed);
        assertEquals(0, ticketMapper.markSlaOverdue(closed.getId()));
    }

    @Test
    public void testSelectOverdueSlaList() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 26, 12, 0);
        // 命中：处理中 + 已过期 + sla_status=0
        TicketDO hit1 = insertSlaTicket("T202612260080", TicketStatusEnum.NEW, now.minusMinutes(1), 0, null);
        TicketDO hit2 = insertSlaTicket("T202612260081", TicketStatusEnum.PROCESSING, now.minusHours(1), 1, null);
        // 不命中：未到期 / 已超时(2) / 待验收 / 已关闭 / 已解决 / 没有 sla_due_time
        insertSlaTicket("T202612260082", TicketStatusEnum.PROCESSING, now.plusMinutes(1), 0, null);
        insertSlaTicket("T202612260083", TicketStatusEnum.PROCESSING, now.minusMinutes(1), 2, null);
        insertSlaTicket("T202612260084", TicketStatusEnum.PENDING_ACCEPT, now.minusMinutes(1), 0, null);
        insertSlaTicket("T202612260085", TicketStatusEnum.CLOSED, now.minusMinutes(1), 0, null);
        insertSlaTicket("T202612260086", TicketStatusEnum.PROCESSING, now.minusMinutes(1), 0, now.minusSeconds(1));
        insertSlaTicket("T202612260087", TicketStatusEnum.PROCESSING, null, 0, null);

        // 调用：游标 0 查全部
        var list = ticketMapper.selectOverdueSlaList(0L, now, 10);
        // 断言：只命中 2 条，按 id 升序
        assertEquals(2, list.size());
        assertEquals(hit1.getId(), list.get(0).getId());
        assertEquals(hit2.getId(), list.get(1).getId());
        // 调用：游标翻页（limit=1，游标=hit1.id 取下一批）
        var next = ticketMapper.selectOverdueSlaList(hit1.getId(), now, 1);
        assertEquals(1, next.size());
        assertEquals(hit2.getId(), next.get(0).getId());
        // 调用：游标超过最后一条 → 空
        assertTrue(ticketMapper.selectOverdueSlaList(hit2.getId(), now, 10).isEmpty());
    }

    @Test
    public void testSelectWarningSlaList() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 26, 12, 0);
        LocalDateTime warnUntil = now.plusMinutes(30);
        // 命中：sla_due_time ∈ [now, warnUntil]，sla_status=0，非待验收/关闭，未解决
        TicketDO hit1 = insertSlaTicket("T202612260090", TicketStatusEnum.PROCESSING, now, 0, null);
        TicketDO hit2 = insertSlaTicket("T202612260091", TicketStatusEnum.ASSIGNED, warnUntil, 0, null);
        // 不命中：窗口之外（早于 now / 晚于 warnUntil）/ 已预警(1) / 已超时(2) / 待验收 / 已关闭 / 已解决
        insertSlaTicket("T202612260092", TicketStatusEnum.PROCESSING, now.minusSeconds(1), 0, null);
        insertSlaTicket("T202612260093", TicketStatusEnum.PROCESSING, warnUntil.plusSeconds(1), 0, null);
        insertSlaTicket("T202612260094", TicketStatusEnum.PROCESSING, now.plusMinutes(10), 1, null);
        insertSlaTicket("T202612260095", TicketStatusEnum.PROCESSING, now.plusMinutes(10), 2, null);
        insertSlaTicket("T202612260096", TicketStatusEnum.PENDING_ACCEPT, now.plusMinutes(10), 0, null);
        insertSlaTicket("T202612260097", TicketStatusEnum.CLOSED, now.plusMinutes(10), 0, null);
        insertSlaTicket("T202612260098", TicketStatusEnum.PROCESSING, now.plusMinutes(10), 0, now.minusSeconds(1));

        var list = ticketMapper.selectWarningSlaList(0L, now, warnUntil, 10);
        assertEquals(2, list.size());
        assertEquals(hit1.getId(), list.get(0).getId());
        assertEquals(hit2.getId(), list.get(1).getId());
        // 游标翻页
        var next = ticketMapper.selectWarningSlaList(hit1.getId(), now, warnUntil, 1);
        assertEquals(1, next.size());
        assertEquals(hit2.getId(), next.get(0).getId());
        assertTrue(ticketMapper.selectWarningSlaList(hit2.getId(), now, warnUntil, 10).isEmpty());
    }

    private TicketDO insertSlaTicket(String ticketNo, TicketStatusEnum status, LocalDateTime slaDueTime,
                                     Integer slaStatus, LocalDateTime resolvedTime) {
        TicketDO ticket = buildTicket(ticketNo);
        ticket.setStatus(status.getStatus());
        ticket.setSlaDueTime(slaDueTime);
        ticket.setSlaStatus(slaStatus);
        ticket.setResolvedTime(resolvedTime);
        ticketMapper.insert(ticket);
        return ticket;
    }

    private static TicketDO buildTicket(String ticketNo) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle("登录失败")
                .setContent("无法登录系统").setPriority(1).setStatus(TicketStatusEnum.NEW.getStatus())
                .setReporterId(1L).setReporterDeptId(100L).setSlaStatus(0);
        ticket.setTenantId(1L);
        return ticket;
    }

}
