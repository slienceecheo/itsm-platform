package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TicketSearchServiceDbImpl} 的单元测试类（默认 db 搜索路径，设计文档 §4.2 / §6.5：db 路径必须有测试）
 */
@Import(TicketSearchServiceDbImpl.class)
public class TicketSearchServiceTest extends BaseDbUnitTest {

    @Resource
    private TicketSearchService ticketSearchService;

    @Resource
    private TicketMapper ticketMapper;

    // ========== keyword ==========

    @Test
    public void testSearch_keywordMatchesTitle() {
        // mock 数据：两条工单，只有一条标题含关键词
        TicketDO titleMatch = insertTicket("T202612260001", "登录失败", "账号密码错误",
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        insertTicket("T202612260002", "打印机故障", "纸张卡住了",
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 准备参数
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("登录");
        // 调用
        PageResult<TicketDO> result = ticketSearchService.search(reqVO);
        // 断言：只命中标题包含关键词的那条
        assertEquals(1L, result.getTotal());
        assertEquals(1, result.getList().size());
        assertEquals(titleMatch.getId(), result.getList().get(0).getId());
    }

    @Test
    public void testSearch_keywordMatchesContent() {
        // mock 数据：标题不含关键词，内容含关键词
        TicketDO contentMatch = insertTicket("T202612260001", "VPN 连不上", "SSO 登录页白屏",
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        insertTicket("T202612260002", "打印机故障", "纸张卡住了",
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 准备参数
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("SSO");
        // 调用
        PageResult<TicketDO> result = ticketSearchService.search(reqVO);
        // 断言：内容命中同样能搜到
        assertEquals(1L, result.getTotal());
        assertEquals(contentMatch.getId(), result.getList().get(0).getId());
    }

    @Test
    public void testSearch_keywordOrNestedWithStatusFilter() {
        // 回归：关键词的 OR 条件必须被 AND 包成嵌套条件，不能绕过 status 过滤。
        //   ticketA：标题含「登录」，但状态是 NEW（不应命中 status=ASSIGNED 的过滤）
        //   ticketB：内容含「登录」，状态 ASSIGNED（应命中）
        // 如果实现写成未嵌套的 like(title).or().like(content)，
        // SQL 会变成 status = ? AND title LIKE ? OR content LIKE ?，ticketA 会因内容命中被错误返回。
        insertTicket("T202612260001", "登录失败", "账号密码错误",
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO assigned = insertTicket("T202612260002", "VPN 故障", "SSO 登录异常",
                TicketStatusEnum.ASSIGNED, TicketPriorityEnum.LOW);
        // 准备参数：keyword + status
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("登录");
        reqVO.setStatus(TicketStatusEnum.ASSIGNED.getStatus());
        // 调用
        PageResult<TicketDO> result = ticketSearchService.search(reqVO);
        // 断言：只返回既满足 status 又满足关键词（标题或内容）的工单
        assertEquals(1L, result.getTotal());
        assertEquals(assigned.getId(), result.getList().get(0).getId());
    }

    // ========== 条件过滤 ==========

    @Test
    public void testSearch_statusFilter() {
        insertTicket("T202612260001", "工单一", "内容一", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO assigned = insertTicket("T202612260002", "工单二", "内容二",
                TicketStatusEnum.ASSIGNED, TicketPriorityEnum.HIGH);
        // 准备参数
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setStatus(TicketStatusEnum.ASSIGNED.getStatus());
        // 调用
        PageResult<TicketDO> result = ticketSearchService.search(reqVO);
        // 断言
        assertEquals(1L, result.getTotal());
        assertEquals(assigned.getId(), result.getList().get(0).getId());
    }

    @Test
    public void testSearch_priorityFilter() {
        TicketDO high = insertTicket("T202612260001", "工单一", "内容一",
                TicketStatusEnum.NEW, TicketPriorityEnum.HIGH);
        insertTicket("T202612260002", "工单二", "内容二", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 准备参数
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setPriority(TicketPriorityEnum.HIGH.getPriority());
        // 调用
        PageResult<TicketDO> result = ticketSearchService.search(reqVO);
        // 断言
        assertEquals(1L, result.getTotal());
        assertEquals(high.getId(), result.getList().get(0).getId());
    }

    @Test
    public void testSearch_createTimeRange() {
        // mock 数据：三条不同创建时间的工单
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 1, 10, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 15, 10, 0);
        LocalDateTime t3 = LocalDateTime.of(2026, 12, 25, 10, 0);
        insertTicketAt("T202612260001", "工单一", t1);
        TicketDO inRange = insertTicketAt("T202612260002", "工单二", t2);
        insertTicketAt("T202612260003", "工单三", t3);
        // 准备参数：范围只覆盖 t2
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setCreateTime(new LocalDateTime[]{
                LocalDateTime.of(2026, 12, 10, 0, 0),
                LocalDateTime.of(2026, 12, 20, 23, 59, 59)});
        // 调用
        PageResult<TicketDO> result = ticketSearchService.search(reqVO);
        // 断言
        assertEquals(1L, result.getTotal());
        assertEquals(inRange.getId(), result.getList().get(0).getId());
    }

    @Test
    public void testSearch_noFilterReturnsAll() {
        TicketDO ticket1 = insertTicket("T202612260001", "工单一", "内容一",
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketDO ticket2 = insertTicket("T202612260002", "工单二", "内容二",
                TicketStatusEnum.ASSIGNED, TicketPriorityEnum.HIGH);
        // 调用：空条件
        PageResult<TicketDO> result = ticketSearchService.search(new TicketSearchReqVO());
        // 断言：返回全部
        assertEquals(2L, result.getTotal());
        assertEquals(Set.of(ticket1.getId(), ticket2.getId()),
                result.getList().stream().map(TicketDO::getId).collect(Collectors.toSet()));
    }

    @Test
    public void testSearch_pageParam() {
        insertTicket("T202612260001", "工单一", "内容一", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        insertTicket("T202612260002", "工单二", "内容二", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        insertTicket("T202612260003", "工单三", "内容三", TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        // 准备参数：第 1 页，每页 2 条
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setPageNo(1);
        reqVO.setPageSize(2);
        // 调用
        PageResult<TicketDO> page1 = ticketSearchService.search(reqVO);
        // 断言：总数 3，第 1 页 2 条；第 2 页 1 条，且两页不重叠
        assertEquals(3L, page1.getTotal());
        assertEquals(2, page1.getList().size());
        reqVO.setPageNo(2);
        PageResult<TicketDO> page2 = ticketSearchService.search(reqVO);
        assertEquals(3L, page2.getTotal());
        assertEquals(1, page2.getList().size());
        assertTrue(page1.getList().stream().map(TicketDO::getId)
                .noneMatch(id -> id.equals(page2.getList().get(0).getId())));
    }

    @Test
    public void testSearch_keywordNoMatch() {
        insertTicket("T202612260001", "登录失败", "账号密码错误",
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW);
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("不存在的关键词");
        PageResult<TicketDO> result = ticketSearchService.search(reqVO);
        assertEquals(0L, result.getTotal());
        assertTrue(result.getList().isEmpty());
    }

    // ========== 工具方法 ==========

    private TicketDO insertTicket(String ticketNo, String title, String content,
                                  TicketStatusEnum status, TicketPriorityEnum priority) {
        return insertTicketAt(ticketNo, title, content, status, priority, null);
    }

    private TicketDO insertTicketAt(String ticketNo, String title, LocalDateTime createTime) {
        return insertTicketAt(ticketNo, title, "内容：" + title,
                TicketStatusEnum.NEW, TicketPriorityEnum.LOW, createTime);
    }

    private TicketDO insertTicketAt(String ticketNo, String title, String content,
                                    TicketStatusEnum status, TicketPriorityEnum priority,
                                    LocalDateTime createTime) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle(title)
                .setContent(content).setStatus(status.getStatus())
                .setPriority(priority.getPriority()).setReporterId(1L)
                .setReporterDeptId(100L).setSlaStatus(0);
        ticket.setCreateTime(createTime);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);
        return ticket;
    }

}
