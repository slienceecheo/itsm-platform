package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.convert.ticket.TicketConvert;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * ITSM 工单搜索接口
 *
 * 底层实现按 `gateway.itsm.search.mode` 在 db / elasticsearch 之间切换（设计文档 §6.5），
 * 对调用方接口形状不变。
 */
@Tag(name = "管理后台 - ITSM 工单搜索")
@RestController
@RequestMapping("/itsm/ticket")
@Validated
public class TicketSearchController {

    @Resource
    private TicketSearchService ticketSearchService;

    @GetMapping("/search")
    @Operation(summary = "搜索工单", description = "关键词（标题/内容模糊匹配）+ 状态、优先级、创建时间范围过滤；实现由 gateway.itsm.search.mode 决定")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:query')")
    public CommonResult<PageResult<TicketRespVO>> searchTicket(@Valid TicketSearchReqVO reqVO) {
        PageResult<TicketDO> pageResult = ticketSearchService.search(reqVO);
        return success(TicketConvert.INSTANCE.convertPage(pageResult));
    }

}
