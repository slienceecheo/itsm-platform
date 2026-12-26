package cn.iocoder.yudao.module.itsm.controller.admin.ticket;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketAssignReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketRejectReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketTaskReqVO;
import cn.iocoder.yudao.module.itsm.service.ticket.TicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 工单流转接口（分派 / 接单 / 处理完成 / 验收）
 *
 * 与 {@link TicketController}（增删查改）分开：这些接口都会推进 Flowable 流程实例，
 * 状态由流程事件投影回写（设计文档 §6.1）。
 *
 * 接口与状态的对应关系（「能跑完 提交 → 分派 → 接单 → 处理完成 → 验收通过 → 关闭」）：
 * <pre>
 *   create（TicketController）   → 0 新建 → 1 已分配（assign 任务创建）
 *   POST /assign                 → 1 已分配（写 assignee_id，handle 任务创建）
 *   POST /accept                 → 2 处理中（工单自己的动作，写 accepted_time，不推进 Flowable）
 *   POST /complete               → 3 待验收（写 resolved_time，accept 任务创建）
 *   POST /acceptance             → 4 已关闭（验收通过，流程结束）
 *   POST /reject-acceptance      → 2 处理中（验收驳回，退回 handle）
 *   POST /reject-assignment      → 1 已分配（处理人退回，退回 assign，清空处理人）
 * </pre>
 *
 * 命名说明：`/accept` 是「接单」（设计文档 §6.3 的 1 → 2），不是「验收」；
 * 验收动作是 `/acceptance`（通过）/ `/reject-acceptance`（驳回），避免与接单混淆。
 *
 * 权限说明：6 个动作统一用 `itsm:ticket:update`（与 `TicketController#updateTicketStatus` 一致）。
 * 不细分 `itsm:ticket:assign` 等字符串，是因为菜单/权限 SQL 尚未建立（Task 12 才收尾文档），
 * 细分权限会导致新字符串在系统里「不存在、没人能配」；真正的「谁能操作哪个节点」由基座 BPM
 * 的任务审批人校验兜底（{@code TASK_OPERATE_FAIL_ASSIGN_NOT_SELF}）。
 */
@Tag(name = "管理后台 - ITSM 工单流转")
@RestController
@RequestMapping("/itsm/ticket")
@Validated
public class TicketTaskController {

    @Resource
    private TicketService ticketService;

    @PostMapping("/assign")
    @Operation(summary = "分派工单", description = "审批通过分派任务并指定处理人；只有流程管理员/部门负责人（分派任务的审批人）可操作")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:update')")
    public CommonResult<Boolean> assignTicket(@Valid @RequestBody TicketAssignReqVO reqVO) {
        ticketService.assignTicket(reqVO.getId(), reqVO.getAssigneeId(), getLoginUserId());
        return success(true);
    }

    @PostMapping("/accept")
    @Operation(summary = "接单", description = "处理人接单：1 已分配 → 2 处理中，写接单时间（不推进 Flowable）")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:update')")
    public CommonResult<Boolean> acceptTicket(@Valid @RequestBody TicketTaskReqVO reqVO) {
        ticketService.acceptTicket(reqVO.getId(), getLoginUserId());
        return success(true);
    }

    @PostMapping("/complete")
    @Operation(summary = "处理完成", description = "处理人提交处理结果：流程进入验收节点，工单 3 待验收，写解决时间")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:update')")
    public CommonResult<Boolean> completeTicket(@Valid @RequestBody TicketTaskReqVO reqVO) {
        ticketService.completeTicket(reqVO.getId(), getLoginUserId());
        return success(true);
    }

    @PostMapping("/acceptance")
    @Operation(summary = "验收通过", description = "提交人验收通过：流程结束，工单 4 已关闭")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:update')")
    public CommonResult<Boolean> approveAcceptance(@Valid @RequestBody TicketTaskReqVO reqVO) {
        ticketService.approveAcceptance(reqVO.getId(), getLoginUserId());
        return success(true);
    }

    @PostMapping("/reject-acceptance")
    @Operation(summary = "验收驳回", description = "提交人验收不通过：退回处理人，工单 3 待验收 → 2 处理中，清空解决时间")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:update')")
    public CommonResult<Boolean> rejectAcceptance(@Valid @RequestBody TicketRejectReqVO reqVO) {
        ticketService.rejectAcceptance(reqVO.getId(), getLoginUserId(), reqVO.getReason());
        return success(true);
    }

    @PostMapping("/reject-assignment")
    @Operation(summary = "处理人退回重新分派", description = "处理人退回：退回分派节点，工单 → 1 已分配，清空处理人与接单时间")
    @PreAuthorize("@ss.hasPermission('itsm:ticket:update')")
    public CommonResult<Boolean> rejectAssignment(@Valid @RequestBody TicketRejectReqVO reqVO) {
        ticketService.rejectAssignment(reqVO.getId(), getLoginUserId(), reqVO.getReason());
        return success(true);
    }

}
