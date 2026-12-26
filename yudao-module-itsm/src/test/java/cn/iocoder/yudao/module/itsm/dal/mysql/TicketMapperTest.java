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

    private static TicketDO buildTicket(String ticketNo) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle("登录失败")
                .setContent("无法登录系统").setPriority(1).setStatus(TicketStatusEnum.NEW.getStatus())
                .setReporterId(1L).setReporterDeptId(100L).setSlaStatus(0);
        ticket.setTenantId(1L);
        return ticket;
    }

}
