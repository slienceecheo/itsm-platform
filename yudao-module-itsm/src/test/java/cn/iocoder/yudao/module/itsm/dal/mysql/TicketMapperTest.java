package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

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
