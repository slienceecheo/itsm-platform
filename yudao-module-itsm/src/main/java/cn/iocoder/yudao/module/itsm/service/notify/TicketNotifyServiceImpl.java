package cn.iocoder.yudao.module.itsm.service.notify;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketNotifyTemplateEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.system.service.notify.NotifySendService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ITSM 工单通知 Service 实现：基座站内信（{@link NotifySendService#sendSingleNotifyToAdmin}）
 *
 * 模板参数（Task 12 建 {@code system_notify_template} 数据时必须声明这些参数名，
 * 基座 {@code NotifySendServiceImpl#validateTemplateParams} 会校验缺一不可）：
 * <ul>
 *     <li>{@code itsm_ticket_assigned}：ticketId / ticketNo / title / priority / priorityName</li>
 *     <li>{@code itsm_ticket_rejected}：ticketId / ticketNo / title / priority / priorityName / reason</li>
 *     <li>{@code itsm_sla_warning} / {@code itsm_sla_overdue}：见 SlaNotifierImpl#buildTemplateParams</li>
 * </ul>
 */
@Service
@Slf4j
public class TicketNotifyServiceImpl implements TicketNotifyService {

    @Resource
    private NotifySendService notifySendService;

    @Override
    public void notifyTicketAssigned(TicketDO ticket) {
        if (ticket == null || ticket.getId() == null) {
            return;
        }
        if (ticket.getAssigneeId() == null) {
            log.warn("[notifyTicketAssigned][工单({}) 没有处理人，跳过分派通知]", ticket.getId());
            return;
        }
        sendQuietly(ticket.getAssigneeId(), TicketNotifyTemplateEnum.TICKET_ASSIGNED,
                buildCommonParams(ticket));
    }

    @Override
    public void notifyTicketRejected(TicketDO ticket, String reason) {
        if (ticket == null || ticket.getId() == null) {
            return;
        }
        // 验收驳回：处理人还在，需要重新处理 → 通知处理人；
        // 处理人退回分派节点：assignee 已被清空（等重新分派）→ 通知提交人，让发起人知道进度
        Long recipientId = ticket.getAssigneeId() != null ? ticket.getAssigneeId() : ticket.getReporterId();
        if (recipientId == null) {
            log.warn("[notifyTicketRejected][工单({}) 没有处理人也没有提交人，跳过退回通知]", ticket.getId());
            return;
        }
        Map<String, Object> params = buildCommonParams(ticket);
        params.put("reason", StrUtil.nullToEmpty(reason));
        sendQuietly(recipientId, TicketNotifyTemplateEnum.TICKET_REJECTED, params);
    }

    /**
     * 发送一条站内信（失败只记录日志，不向上抛）
     *
     * @param userId       接收人编号
     * @param templateEnum 模板
     * @param params       模板参数
     */
    private void sendQuietly(Long userId, TicketNotifyTemplateEnum templateEnum, Map<String, Object> params) {
        try {
            notifySendService.sendSingleNotifyToAdmin(userId, templateEnum.getCode(), params);
        } catch (Exception ex) {
            // 常见原因：模板还没在 system_notify_template 初始化（NOTIFY_TEMPLATE_NOT_EXISTS）、模板参数缺失。
            // 通知是旁路：工单状态已落库，不能因为通知失败回滚业务或让 MQ 消息重投。
            log.error("[sendQuietly][向用户({}) 发送站内信({}) 失败]", userId, templateEnum.getCode(), ex);
        }
    }

    /**
     * 组装通用模板参数（工单标识 + 优先级）
     *
     * 全部转成 String：模板渲染用的是字符串替换，统一类型后不会出现「Integer 4 渲染成 4.0」之类的问题；
     * 与 {@code SlaNotifierImpl#buildTemplateParams} 保持一致。
     */
    private static Map<String, Object> buildCommonParams(TicketDO ticket) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("ticketId", String.valueOf(ticket.getId()));
        params.put("ticketNo", StrUtil.nullToEmpty(ticket.getTicketNo()));
        params.put("title", StrUtil.nullToEmpty(ticket.getTitle()));
        params.put("priority", ticket.getPriority() != null ? String.valueOf(ticket.getPriority()) : "");
        TicketPriorityEnum priority = ticket.getPriority() != null
                ? TicketPriorityEnum.valueOf(ticket.getPriority()) : null;
        params.put("priorityName", priority != null ? priority.getName() : "");
        return params;
    }

}
