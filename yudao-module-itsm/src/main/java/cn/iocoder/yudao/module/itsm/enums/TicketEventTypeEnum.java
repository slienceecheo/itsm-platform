package cn.iocoder.yudao.module.itsm.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * ITSM 工单事件类型枚举（设计文档 §6.5 / §6.6：工单变更 → 事件 → 通知 / 索引）
 *
 * 消费者处理时按 {@code ticketId} 重新读库，事件类型只决定「做什么」：
 * <ul>
 *     <li>{@link #TICKET_CREATED} / {@link #TICKET_UPDATED}：只同步搜索索引（无通知）；</li>
 *     <li>{@link #TICKET_ASSIGNED}：通知处理人（模板 {@code itsm_ticket_assigned}）+ 同步索引；</li>
 *     <li>{@link #TICKET_REJECTED}：通知「需要重新处理的人」（模板 {@code itsm_ticket_rejected}）+ 同步索引；</li>
 *     <li>{@link #TICKET_DELETED}：只删搜索索引。</li>
 * </ul>
 *
 * 注意：{@link #TICKET_UPDATED} 由「接单 / 处理完成 / 验收通过」等动作发布，用来把状态变化同步进 ES；
 * db 搜索模式没有索引消费者，处理器会在读库前就短路（见 {@code TicketEventProcessor}）。
 */
@Getter
@AllArgsConstructor
public enum TicketEventTypeEnum {

    /**
     * 创建工单（通知：无；索引：upsert）
     */
    TICKET_CREATED("ticket_created"),
    /**
     * 工单状态 / 字段变更（通知：无；索引：upsert）
     */
    TICKET_UPDATED("ticket_updated"),
    /**
     * 分派工单（通知：处理人，模板 itsm_ticket_assigned；索引：upsert）
     */
    TICKET_ASSIGNED("ticket_assigned"),
    /**
     * 退回工单（验收驳回 / 处理人退回，模板 itsm_ticket_rejected；索引：upsert）
     */
    TICKET_REJECTED("ticket_rejected"),
    /**
     * 删除工单（索引：delete）
     *
     * 当前还没有删除接口，事件类型先定义好，监听器与索引删除路径可单测；
     * 后续加「逻辑删除工单」接口时直接发布该事件即可。
     */
    TICKET_DELETED("ticket_deleted");

    /**
     * 事件类型标识（日志 / MQ 消息里使用）
     */
    private final String type;

    /**
     * 是否需要发通知（其余类型只做索引同步）
     */
    public boolean isNotify() {
        return this == TICKET_ASSIGNED || this == TICKET_REJECTED;
    }

}
