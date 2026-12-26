package cn.iocoder.yudao.module.itsm.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.framework.tenant.core.job.TenantJob;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchIndexService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.MODE_ELASTICSEARCH;
import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.PROPERTY_SEARCH_MODE;

/**
 * ES 全量同步定时任务（兜底，设计文档 §6.5：事件同步 + 定时全量同步兜底）
 *
 * 仅在 {@code gateway.itsm.search.mode=elasticsearch} 时装配。
 * 用法：在基座 yudao-module-infra 的「定时任务」界面新增任务：
 * - 任务处理器（bean 名）：{@code ticketEsSyncJob}（与 {@link #BEAN_NAME} 一致）
 * - CRON：例如每 10 分钟一次 {@code 0 0/10 * * * ?}
 * - 任务参数：无
 *
 * 多租户：与 {@code SlaScanJob} 相同用基座 {@link TenantJob}——Quartz 线程没有租户上下文，
 * 基座按租户逐个执行 {@link TicketSearchIndexService#syncAll()}（每个租户只同步自己的工单，见 syncAll 注释）。
 */
@Component(TicketEsSyncJob.BEAN_NAME)
@ConditionalOnProperty(name = PROPERTY_SEARCH_MODE, havingValue = MODE_ELASTICSEARCH)
@Slf4j
public class TicketEsSyncJob implements JobHandler {

    /**
     * 定时任务处理器 bean 名（infra 的定时任务配置里填这个）
     */
    public static final String BEAN_NAME = "ticketEsSyncJob";

    @Resource
    private TicketSearchIndexService ticketSearchIndexService;

    @Override
    @TenantJob
    public String execute(String param) {
        int count = ticketSearchIndexService.syncAll();
        log.info("[execute][ES 工单全量同步完成，同步({})张工单]", count);
        return "ok";
    }

}
