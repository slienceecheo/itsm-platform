package cn.iocoder.yudao.module.itsm.service.sla;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;
import cn.iocoder.yudao.module.system.api.dept.DeptApi;
import cn.iocoder.yudao.module.system.api.dept.dto.DeptRespDTO;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import cn.iocoder.yudao.module.system.service.notify.NotifySendService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SLA 通知器默认实现：通过基座站内信（{@link NotifySendService}）通知
 *
 * 通知对象（设计文档 §6.4）：
 * 1. 已分派处理人：处理人 + 处理人所在部门负责人（{@code AdminUserApi.getUser(assigneeId).deptId}
 *    → {@code DeptApi.getDept(deptId).leaderUserId}）；
 * 2. 还没分派处理人：提交人 + 提交人部门负责人（建单快照 {@code reporterDeptId}）。
 *
 * 同一人只发一条（处理人恰好是部门负责人时不重复发）；不改派处理人。
 * 站内信模板编码：{@code itsm_sla_warning} / {@code itsm_sla_overdue}（见 {@link SlaNotifyLevelEnum}）。
 * 模板不存在或发送失败只记录日志，不向上抛（扫描不能因为通知失败而回滚）。
 */
@Service
@Slf4j
public class SlaNotifierImpl implements SlaNotifier {

    @Resource
    private AdminUserApi adminUserApi;

    @Resource
    private DeptApi deptApi;

    @Resource
    private NotifySendService notifySendService;

    @Override
    public void notify(TicketDO ticket, SlaNotifyLevelEnum level) {
        // 1. 计算通知对象（处理人 + 部门负责人，或提交人 + 部门负责人）
        List<Long> recipientIds = resolveRecipients(ticket);
        if (CollUtil.isEmpty(recipientIds)) {
            log.warn("[notify][工单({}) 没有可通知的对象，跳过 SLA({}) 通知]", ticket.getId(), level.getLevel());
            return;
        }
        // 2. 逐个发送站内信（失败只记日志，不影响其它接收人）
        Map<String, Object> templateParams = buildTemplateParams(ticket, level);
        for (Long recipientId : recipientIds) {
            try {
                notifySendService.sendSingleNotifyToAdmin(recipientId, level.getTemplateCode(), templateParams);
            } catch (Exception ex) {
                // 例如：模板还没在数据库初始化（Task 8 负责）→ NOTIFY_TEMPLATE_NOT_EXISTS
                log.error("[notify][工单({}) 向用户({}) 发送 SLA 通知({}) 失败]",
                        ticket.getId(), recipientId, level.getTemplateCode(), ex);
            }
        }
    }

    /**
     * 计算通知对象编号列表（去重、保持顺序）
     *
     * @param ticket 工单
     * @return 接收人编号列表
     */
    private List<Long> resolveRecipients(TicketDO ticket) {
        Set<Long> recipients = new LinkedHashSet<>();
        if (ticket.getAssigneeId() != null) {
            // 已分派：处理人 + 处理人所在部门负责人
            recipients.add(ticket.getAssigneeId());
            AdminUserRespDTO assignee = getUserQuietly(ticket.getAssigneeId());
            if (assignee != null) {
                recipients.add(getDeptLeaderQuietly(assignee.getDeptId()));
            }
        } else {
            // 未分派：提交人 + 提交人部门负责人（建单时快照的 reporterDeptId）
            if (ticket.getReporterId() != null) {
                recipients.add(ticket.getReporterId());
            }
            recipients.add(getDeptLeaderQuietly(ticket.getReporterDeptId()));
        }
        recipients.remove(null);
        return new ArrayList<>(recipients);
    }

    /**
     * 查询用户（异常时返回 null，不影响主接收人通知）
     */
    private AdminUserRespDTO getUserQuietly(Long userId) {
        try {
            return adminUserApi.getUser(userId);
        } catch (Exception ex) {
            log.warn("[getUserQuietly][查询用户({})失败，跳过其部门负责人]", userId, ex);
            return null;
        }
    }

    /**
     * 查询部门负责人编号（部门不存在 / 没设负责人 / 查询异常时返回 null）
     */
    private Long getDeptLeaderQuietly(Long deptId) {
        if (deptId == null) {
            return null;
        }
        try {
            DeptRespDTO dept = deptApi.getDept(deptId);
            return dept != null ? dept.getLeaderUserId() : null;
        } catch (Exception ex) {
            log.warn("[getDeptLeaderQuietly][查询部门({})负责人失败]", deptId, ex);
            return null;
        }
    }

    /**
     * 组装站内信模板参数
     *
     * @param ticket 工单
     * @param level  通知级别
     * @return 模板参数
     */
    private static Map<String, Object> buildTemplateParams(TicketDO ticket, SlaNotifyLevelEnum level) {
        return Map.of(
                "ticketId", String.valueOf(ticket.getId()),
                "ticketNo", ticket.getTicketNo() != null ? ticket.getTicketNo() : "",
                "title", ticket.getTitle() != null ? ticket.getTitle() : "",
                "priority", ticket.getPriority() != null ? String.valueOf(ticket.getPriority()) : "",
                "slaDueTime", ticket.getSlaDueTime() != null ? ticket.getSlaDueTime().toString() : "",
                "level", level.getLevel());
    }

}
