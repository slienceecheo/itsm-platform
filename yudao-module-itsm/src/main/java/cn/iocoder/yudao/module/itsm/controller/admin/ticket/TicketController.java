package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.idempotent.core.annotation.Idempotent;
import cn.iocoder.yudao.framework.idempotent.core.keyresolver.impl.UserIdempotentKeyResolver;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketUpdateStatusReqVO;
import cn.iocoder.yudao.module.itsm.convert.ticket.TicketConvert;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserDeptId;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - ITSM 工单")
@RestController
@RequestMapping("/itsm/ticket")
@Validated
public class TicketController {

    @Resource
    private TicketService ticketService;

    @PostMapping("/create")
    @Operation(summary = "创建工单")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:create')")
    // 防重复提交：使用基座的 @Idempotent（不自己写 SETNX）。
    // keyResolver 用「用户级」（方法 + 参数 + userId + userType），避免 A 用户提交后把 B 用户同样内容的工单挡住；
    // 同一用户 5 秒内提交完全相同的工单会被拒绝。
    @Idempotent(timeout = 5, keyResolver = UserIdempotentKeyResolver.class,
            message = "工单正在提交中，请勿重复操作")
    public CommonResult<Long> createTicket(@Valid @RequestBody TicketCreateReqVO createReqVO) {
        Long id = ticketService.createTicket(getLoginUserId(), getLoginUserDeptId(), createReqVO);
        return success(id);
    }

    @GetMapping("/page")
    @Operation(summary = "查询工单分页")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:query')")
    public CommonResult<PageResult<TicketRespVO>> getTicketPage(@Valid TicketPageReqVO pageReqVO) {
        PageResult<TicketDO> pageResult = ticketService.getTicketPage(pageReqVO);
        return success(TicketConvert.INSTANCE.convertPage(pageResult));
    }

    @GetMapping("/get")
    @Operation(summary = "查询工单详情")
    @Parameter(name = "id", description = "工单编号", required = true, example = "1024")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:query')")
    public CommonResult<TicketRespVO> getTicket(@RequestParam("id") Long id) {
        TicketDO ticket = ticketService.getTicket(id);
        return success(TicketConvert.INSTANCE.convert(ticket));
    }

    @PostMapping("/update-status")
    @Operation(summary = "更新工单状态", description = "CAS 条件更新：只有当前状态等于 from 时才更新为 to")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:update')")
    public CommonResult<Boolean> updateTicketStatus(@Valid @RequestBody TicketUpdateStatusReqVO updateReqVO) {
        ticketService.updateTicketStatus(updateReqVO.getId(),
                getStatusEnum(updateReqVO.getFrom()), getStatusEnum(updateReqVO.getTo()));
        return success(true);
    }

    /**
     * 状态值转换为枚举
     *
     * 注意：Controller 已通过 @InEnum 校验，这里仅做转换
     */
    private static TicketStatusEnum getStatusEnum(Integer status) {
        return TicketStatusEnum.valueOf(status);
    }

}
