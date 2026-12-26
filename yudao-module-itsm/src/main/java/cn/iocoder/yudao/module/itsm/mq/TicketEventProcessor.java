package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.datapermission.core.util.DataPermissionUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.service.notify.TicketNotifyService;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchIndexService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 工单事件处理器：三种消费入口（local / redis / rabbitmq）共用的业务逻辑
 *
 * 处理分两步（设计文档 §6.5 + §6.6）：
 * <ol>
 *     <li>通知：{@link TicketNotifyService} → 基座站内信；</li>
 *     <li>索引：{@link TicketSearchIndexService#upsert}（删除事件走 {@link TicketSearchIndexService#delete}）→
 *         仅 {@code gateway.itsm.search.mode=elasticsearch} 时存在该 Bean（Task 7 留下的「索引没人写」在这里接上）。</li>
 * </ol>
 *
 * 为什么「按 ticketId 重新读库」而不是用事件里的快照：MQ 消费可能晚于后续变更，
 * 读库才能拿到当时的处理人 / 状态 / SLA 状态；通知内容与工单详情因此不会打架。
 *
 * 幂等 / 失败语义：
 * <ul>
 *     <li>通知：模板缺失、接收人无效等异常都被 {@link TicketNotifyService} 吞掉（站内信是旁路）；</li>
 *     <li>索引：写 ES 失败只记录日志，不抛出——否则 Redis Stream 会不断重投、RabbitMQ 会进死信；
 *         全量同步任务（{@code TicketEsSyncJob}）负责兜底；</li>
 *     <li>重复事件：索引 upsert 本身幂等（_id = 工单编号），通知可能重复（本地事件不会，MQ 的 at-least-once
 *         语义下可接受；SLA 通知的防重由 Task 6 的三层机制负责，与本类无关）。</li>
 * </ul>
 */
@Component
@Slf4j
public class TicketEventProcessor {

    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private TicketNotifyService ticketNotifyService;

    /**
     * ES 索引同步只在 elasticsearch 模式装配；db 模式取到 null（用 ObjectProvider 避免强制依赖）
     */
    @Resource
    private ObjectProvider<TicketSearchIndexService> ticketSearchIndexServiceProvider;

    /**
     * 处理一条工单事件
     *
     * @param event 事件
     */
    public void process(TicketEvent event) {
        // 事件消费是系统上下文（本地事件同步消费时线程上可能还挂着发布者的登录用户）：
        // 忽略数据权限，按 ticketId 读库拿全量数据（与 SLA 扫描 / Flowable 监听器口径一致）
        DataPermissionUtils.executeIgnore(() -> doProcessInEventTenant(event));
    }

    private void doProcessInEventTenant(TicketEvent event) {
        if (event == null || event.getType() == null || event.getTicketId() == null) {
            log.warn("[process][收到不完整的工单事件({})，跳过]", event);
            return;
        }
        TicketSearchIndexService indexService = ticketSearchIndexServiceProvider.getIfAvailable();
        // 快速短路：db 模式下索引消费者不存在，且该事件类型没有通知 → 不用读库
        if (indexService == null && !event.getType().isNotify()) {
            return;
        }
        Long tenantId = event.getTenantId();
        if (tenantId == null) {
            // 兜底：本地事件同步消费 / MQ 拦截器恢复后，线程上可能已有租户上下文
            tenantId = TenantContextHolder.getTenantId();
        }
        if (tenantId == null) {
            // 生产路径下 TicketEvent.of 一定带租户（TicketDO.tenantId 或发布时 TenantContextHolder）；
            // 走到这里说明事件不完整（例如测试切片或历史消息）。不能「静默」在无租户上下文下处理：
            // 记 warn 并显式声明忽略租户（executeIgnore），与基座系统上下文口径一致。
            log.warn("[process][工单事件({}) 缺少租户编号，按显式忽略租户处理]", event);
            TenantUtils.executeIgnore(() -> doProcess(event, indexService));
            return;
        }
        // 统一在事件所属租户下处理：Redis 的租户由基座拦截器恢复、Rabbit 由 InvocableHandlerMethod 恢复，
        // local 事件则直接使用发布线程的租户上下文；这里再包一层保证三种模式行为一致（并可在无上下文时兜底）。
        TenantUtils.execute(tenantId, () -> doProcess(event, indexService));
    }

    private void doProcess(TicketEvent event, TicketSearchIndexService indexService) {
        TicketEventTypeEnum type = event.getType();
        // 1. 删除事件：只需要删索引，不需要读库
        if (type == TicketEventTypeEnum.TICKET_DELETED) {
            deleteIndexQuietly(indexService, event.getTicketId());
            return;
        }
        // 2. 读库：通知与索引都要最新数据
        TicketDO ticket = ticketMapper.selectById(event.getTicketId());
        if (ticket == null) {
            // 工单已被删除 / 事件与工单不在同一租户：清理残留索引后跳过（避免搜出已不存在的工单）
            log.warn("[doProcess][工单({}) 不存在（事件类型 {}），清理索引后跳过]", event.getTicketId(), type.getType());
            deleteIndexQuietly(indexService, event.getTicketId());
            return;
        }
        // 3. 通知（只对分派 / 退回；失败已在 NotifyService 内部吞掉）
        if (type == TicketEventTypeEnum.TICKET_ASSIGNED) {
            ticketNotifyService.notifyTicketAssigned(ticket);
        } else if (type == TicketEventTypeEnum.TICKET_REJECTED) {
            ticketNotifyService.notifyTicketRejected(ticket, event.getReason());
        }
        // 4. 索引（elasticsearch 模式才有；失败只记日志）
        upsertIndexQuietly(indexService, ticket);
    }

    private void upsertIndexQuietly(TicketSearchIndexService indexService, TicketDO ticket) {
        if (indexService == null) {
            return;
        }
        try {
            indexService.upsert(ticket);
        } catch (Exception ex) {
            log.error("[upsertIndexQuietly][工单({}) 写入搜索索引失败]", ticket.getId(), ex);
        }
    }

    private void deleteIndexQuietly(TicketSearchIndexService indexService, Long ticketId) {
        if (indexService == null) {
            return;
        }
        try {
            indexService.delete(ticketId);
        } catch (Exception ex) {
            log.error("[deleteIndexQuietly][工单({}) 删除搜索索引失败]", ticketId, ex);
        }
    }

}
