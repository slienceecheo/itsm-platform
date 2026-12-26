package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchService;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.List;

import static cn.iocoder.yudao.framework.test.core.util.RandomUtils.randomPojo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketSearchController} 的单元测试类
 *
 * 只测接口约定（URL / 权限 / 转换为 VO）；搜索逻辑在 {@link cn.iocoder.yudao.module.itsm.service.search.TicketSearchServiceTest} 覆盖。
 */
public class TicketSearchControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketSearchController ticketSearchController;

    @Mock
    private TicketSearchService ticketSearchService;

    @Test
    public void testRequestMapping() {
        assertEquals("/itsm/ticket", TicketSearchController.class.getAnnotation(RequestMapping.class).value()[0]);
    }

    @Test
    public void testSearchTicket_contract() throws NoSuchMethodException {
        Method method = TicketSearchController.class.getMethod("searchTicket", TicketSearchReqVO.class);
        // 断言 URL
        assertEquals("/search", method.getAnnotation(GetMapping.class).value()[0]);
        // 断言权限
        assertEquals("@ss.hasPermission('itsm:ticket:query')",
                method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testSearchTicket_success() {
        // mock 数据
        TicketDO ticket = randomPojo(TicketDO.class, o -> o.setId(10L).setTicketNo("T202612260001"));
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("登录");
        when(ticketSearchService.search(reqVO)).thenReturn(new PageResult<>(List.of(ticket), 1L));
        // 调用
        CommonResult<PageResult<TicketRespVO>> result = ticketSearchController.searchTicket(reqVO);
        // 断言：DO -> VO 转换、委托给 TicketSearchService
        assertEquals(0, result.getCode());
        assertEquals(1L, result.getData().getTotal());
        assertEquals(1, result.getData().getList().size());
        assertEquals(10L, result.getData().getList().get(0).getId());
        assertEquals("T202612260001", result.getData().getList().get(0).getTicketNo());
        verify(ticketSearchService).search(reqVO);
    }

    @Test
    public void testSearchTicket_empty() {
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        when(ticketSearchService.search(reqVO)).thenReturn(new PageResult<>(List.of(), 0L));
        CommonResult<PageResult<TicketRespVO>> result = ticketSearchController.searchTicket(reqVO);
        assertEquals(0L, result.getData().getTotal());
        assertEquals(0, result.getData().getList().size());
    }

}
