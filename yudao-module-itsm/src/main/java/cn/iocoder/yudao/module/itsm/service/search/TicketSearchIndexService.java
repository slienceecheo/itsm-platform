package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsMapper;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.MODE_ELASTICSEARCH;
import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.PROPERTY_SEARCH_MODE;

/**
 * ITSM 工单搜索索引同步 Service（仅 elasticsearch 模式装配）
 *
 * 设计文档 §6.5：工单变更 → 事件 → 监听器写 ES；再加「定时全量同步」兜底。
 * <ul>
 *     <li>{@link #upsert(TicketDO)} / {@link #delete(Long)}：给事件监听器调用（{@code TicketEventProcessor}
 *         在 elasticsearch 模式下写索引，Task 8 已接上）；</li>
 *     <li>{@link #syncAll()}：全量兜底（由 {@code TicketEsSyncJob} 按租户触发），按 id 游标分批，避免一次加载全表。</li>
 * </ul>
 *
 * 为什么不放在 {@link TicketSearchServiceEsImpl}：同步是「写」侧能力，搜索是「读」侧能力，
 * 分开后读侧的单测（mock Mapper）不用关心写侧依赖。
 */
@Service
@ConditionalOnProperty(name = PROPERTY_SEARCH_MODE, havingValue = MODE_ELASTICSEARCH)
@Slf4j
public class TicketSearchIndexService {

    /**
     * 全量同步的单批条数
     */
    static final int SYNC_BATCH_SIZE = 500;

    @Resource
    private TicketEsMapper ticketEsMapper;
    @Resource
    private TicketMapper ticketMapper;

    /**
     * 写入 / 更新一条工单索引
     *
     * Easy-ES 的 {@code insert} 在 {@code @IndexId(type = CUSTOMIZE)} 下是以 id 为 _id 的覆盖写，
     * 因此重复同步同一条工单是幂等的。
     *
     * @param ticket 工单
     */
    public void upsert(TicketDO ticket) {
        if (ticket == null || ticket.getId() == null) {
            return;
        }
        ticketEsMapper.insert(BeanUtils.toBean(ticket, TicketEsDO.class));
    }

    /**
     * 删除一条工单索引
     *
     * @param ticketId 工单编号
     */
    public void delete(Long ticketId) {
        if (ticketId == null) {
            return;
        }
        ticketEsMapper.deleteById(ticketId);
    }

    /**
     * 全量同步（兜底）：按 id 游标分批读取 DB 并写入 ES
     *
     * 租户说明（补 Task 7 评审 Important 项）：
     * <ol>
     *     <li>租户过滤由基座 MyBatis 租户拦截器自动加在 DB 查询上；索引里存 tenantId，
     *         检索时（{@link TicketEsQueryBuilder}）再按租户过滤；</li>
     *     <li>因此本方法**必须在某个租户上下文下调用**：Quartz 定时任务
     *         （{@code TicketEsSyncJob}）标了基座 {@code @TenantJob}，由基座按租户逐个执行；
     *         若在无租户上下文直接调用，DB 租户拦截器会抛 NPE（与 db 搜索一致），
     *         而不是静默同步全部租户的数据——这里显式校验并给出更清晰的错误提示。</li>
     * </ol>
     *
     * @return 同步条数
     * @throws IllegalStateException 当前没有租户编号时
     */
    @DataPermission(enable = false) // 全量同步是系统任务：按租户同步全部工单到索引，不能按当前用户数据范围过滤
    public int syncAll() {
        Long tenantId = cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException(
                    "TicketSearchIndexService.syncAll() 必须在租户上下文中执行（定时任务请使用 @TenantJob 按租户逐个调用）");
        }
        int total = 0;
        long lastId = 0L;
        while (true) {
            // 注意：租户过滤由基座 MyBatis 租户拦截器自动加在 DB 查询上（本方法入口已校验必须有租户上下文）
            List<TicketDO> tickets = ticketMapper.selectListLimitN(
                    new LambdaQueryWrapperX<TicketDO>()
                            .gt(TicketDO::getId, lastId)
                            .orderByAsc(TicketDO::getId),
                    SYNC_BATCH_SIZE);
            if (tickets.isEmpty()) {
                return total;
            }
            for (TicketDO ticket : tickets) {
                upsert(ticket);
            }
            total += tickets.size();
            lastId = tickets.get(tickets.size() - 1).getId();
            if (tickets.size() < SYNC_BATCH_SIZE) {
                return total;
            }
        }
    }

}
