package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工单列表深分页（延迟关联）的单元测试类（设计文档 §6.8.2）
 *
 * 覆盖：{@link TicketMapper#selectPageByDeferredJoin} / {@link TicketMapper#selectCountByDeferredJoin}
 * 的过滤（status / priority）、排序（id 倒序）、分页边界（offset / limit）、租户隔离、逻辑删除排除。
 */
public class TicketPageTest extends BaseDbUnitTest {

    @Resource
    private TicketMapper ticketMapper;

    @BeforeEach
    public void setUp() {
        TenantContextHolder.setTenantId(1L);
    }

    @AfterEach
    public void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    public void testSelectPageByDeferredJoin_orderAndPaging() {
        // mock 数据：同租户 5 条工单（状态都为 NEW）
        for (int i = 1; i <= 5; i++) {
            insertTicket("T20261226000" + i, TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 1L);
        }

        // 调用：第 1 页（offset 0，limit 2）→ 按 id 倒序的前 2 条
        List<Long> allIds = ticketMapper.selectList().stream().map(TicketDO::getId).sorted().toList();
        List<TicketDO> page1 = ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(),
                null, 0, 2);
        assertEquals(2, page1.size());
        assertEquals(allIds.get(4), page1.get(0).getId());
        assertEquals(allIds.get(3), page1.get(1).getId());
        assertTrue(page1.get(0).getId() > page1.get(1).getId());

        // 调用：第 2 页（offset 2，limit 2）
        List<TicketDO> page2 = ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(),
                null, 2, 2);
        assertEquals(2, page2.size());
        assertEquals(allIds.get(2), page2.get(0).getId());
        assertEquals(allIds.get(1), page2.get(1).getId());

        // 调用：第 3 页（offset 4，limit 2）→ 只剩 1 条
        List<TicketDO> page3 = ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(),
                null, 4, 2);
        assertEquals(1, page3.size());
        assertEquals(allIds.get(0), page3.get(0).getId());

        // 调用：offset 超出总数 → 空
        assertTrue(ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(), null, 10, 2)
                .isEmpty());
        // 总数
        assertEquals(5L, ticketMapper.selectCountByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(), null));
    }

    @Test
    public void testSelectPageByDeferredJoin_filterStatusAndPriority() {
        // mock 数据：不同 status / priority 组合
        insertTicket("T202612260001", TicketStatusEnum.NEW, TicketPriorityEnum.HIGH, 1L);
        insertTicket("T202612260002", TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 1L);
        insertTicket("T202612260003", TicketStatusEnum.ASSIGNED, TicketPriorityEnum.HIGH, 1L);
        TicketDO assignedLow = insertTicket("T202612260004", TicketStatusEnum.ASSIGNED, TicketPriorityEnum.LOW, 1L);

        // status 过滤
        assertEquals(2L, ticketMapper.selectCountByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(), null));
        List<TicketDO> assigned = ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.ASSIGNED.getStatus(),
                null, 0, 10);
        assertEquals(2, assigned.size());

        // status + priority 过滤（命中 idx_status_priority 复合索引覆盖的场景）
        List<TicketDO> assignedLowList = ticketMapper.selectPageByDeferredJoin(1L,
                TicketStatusEnum.ASSIGNED.getStatus(), TicketPriorityEnum.LOW.getPriority(), 0, 10);
        assertEquals(1, assignedLowList.size());
        assertEquals(assignedLow.getId(), assignedLowList.get(0).getId());
        assertEquals(1L, ticketMapper.selectCountByDeferredJoin(1L,
                TicketStatusEnum.ASSIGNED.getStatus(), TicketPriorityEnum.LOW.getPriority()));

        // status + priority 无命中 → 空 + 0
        assertTrue(ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.CLOSED.getStatus(),
                TicketPriorityEnum.URGENT.getPriority(), 0, 10).isEmpty());
        assertEquals(0L, ticketMapper.selectCountByDeferredJoin(1L, TicketStatusEnum.CLOSED.getStatus(),
                TicketPriorityEnum.URGENT.getPriority()));
    }

    @Test
    public void testSelectPageByDeferredJoin_tenantIsolationAndNotDeleted() {
        // mock 数据：租户 1 两条，租户 2 一条
        TicketDO tenant1 = insertTicket("T202612260001", TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 1L);
        insertTicket("T202612260002", TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 1L);
        insertTicket("T202612260003", TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 2L);

        // 租户 1 只能看到自己的 2 条
        List<TicketDO> tenant1List = ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(),
                null, 0, 10);
        assertEquals(2, tenant1List.size());
        assertEquals(Set.of(1L), tenant1List.stream().map(TicketDO::getTenantId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2L, ticketMapper.selectCountByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(), null));

        // 租户 2 只能看到自己的 1 条
        List<TicketDO> tenant2List = ticketMapper.selectPageByDeferredJoin(2L, TicketStatusEnum.NEW.getStatus(),
                null, 0, 10);
        assertEquals(1, tenant2List.size());
        assertEquals(2L, tenant2List.get(0).getTenantId());

        // 逻辑删除的工单不返回（deleted = 1）
        TicketDO deleted = insertTicket("T202612260004", TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 1L);
        ticketMapper.deleteById(deleted.getId());
        List<TicketDO> afterDelete = ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(),
                null, 0, 10);
        assertEquals(2, afterDelete.size());
        assertFalse(afterDelete.stream().anyMatch(t -> t.getId().equals(deleted.getId())));
        assertEquals(2L, ticketMapper.selectCountByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(), null));
    }

    @Test
    public void testSelectPageByDeferredJoin_offsetBeyondTotal_returnsEmpty() {
        // 边界：只有 1 条数据，offset=1 时返回空，不报错
        insertTicket("T202612260001", TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 1L);
        assertTrue(ticketMapper.selectPageByDeferredJoin(1L, null, null, 1, 10).isEmpty());
        assertEquals(1, ticketMapper.selectPageByDeferredJoin(1L, null, null, 0, 10).size());
    }

    @Test
    public void testSelectPageByDeferredJoin_deepPageMatchesNormalPage() {
        // 场景：模拟深分页与普通分页的结果一致（同一个 offset / limit，按 id 倒序的切片相同）
        for (int i = 1; i <= 12; i++) {
            insertTicket(String.format("T20261226%04d", i), TicketStatusEnum.NEW, TicketPriorityEnum.LOW, 1L);
        }
        long offset = 10;
        int limit = 5;
        List<TicketDO> deferred = ticketMapper.selectPageByDeferredJoin(1L, TicketStatusEnum.NEW.getStatus(),
                null, offset, limit);
        // 普通分页（MP selectPage）作为对照：pageNo=3, pageSize=5 → offset=10
        PageParam pageParam = new PageParam();
        pageParam.setPageNo(3);
        pageParam.setPageSize(limit);
        PageResult<TicketDO> normal = ticketMapper.selectPage(pageParam,
                new LambdaQueryWrapperX<TicketDO>()
                        .eq(TicketDO::getStatus, TicketStatusEnum.NEW.getStatus())
                        .orderByDesc(TicketDO::getId));
        assertEquals(normal.getTotal(), ticketMapper.selectCountByDeferredJoin(1L,
                TicketStatusEnum.NEW.getStatus(), null));
        assertEquals(normal.getList().stream().map(TicketDO::getId).toList(),
                deferred.stream().map(TicketDO::getId).toList());
        assertEquals(2, deferred.size());
        assertTrue(new HashSet<>(deferred.stream().map(TicketDO::getId).toList()).size() == deferred.size());
    }

    private TicketDO insertTicket(String ticketNo, TicketStatusEnum status, TicketPriorityEnum priority, Long tenantId) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle("标题-" + ticketNo)
                .setContent("内容").setPriority(priority.getPriority()).setStatus(status.getStatus())
                .setReporterId(1L).setReporterDeptId(100L).setSlaStatus(0);
        ticket.setTenantId(tenantId);
        ticketMapper.insert(ticket);
        return ticket;
    }

}
