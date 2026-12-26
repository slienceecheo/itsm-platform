package cn.iocoder.yudao.module.itsm.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.framework.tenant.core.job.TenantJob;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * SLA 扫描定时任务（Quartz {@link JobHandler}）
 *
 * 用法：在基座 yudao-module-infra 的「定时任务」界面新增任务：
 * - 任务处理器（bean 名）：{@code slaScanJob}（与 {@link #BEAN_NAME} 一致，基座 JobHandlerInvoker 按 bean 名取 handler）
 * - CRON：每分钟一次，例如 {@code 0 * * * * ?}
 * - 任务参数：无
 *
 * 多租户：{@link TenantJob} 让基座按租户逐个执行（Quartz 线程没有租户上下文，TenantBaseDO 表必须有租户才能查）。
 *
 * 并发：基座 {@code JobHandlerInvoker} 自带 {@code @DisallowConcurrentExecution} 防同一实例内并发；
 * 多实例之间由 SLA 状态 CAS 条件更新 + {@code @Lock4j} + Redis 已通知标记防重（见设计文档 §6.4）。
 */
@Component(SlaScanJob.BEAN_NAME)
@Slf4j
public class SlaScanJob implements JobHandler {

    /**
     * 定时任务处理器 bean 名（infra 的定时任务配置里填这个）
     */
    public static final String BEAN_NAME = "slaScanJob";

    @Resource
    private SlaService slaService;

    @Override
    @TenantJob
    public String execute(String param) {
        int count = slaService.scanOnce(LocalDateTime.now());
        log.info("[execute][SLA 扫描完成，处理({})张工单]", count);
        return "ok";
    }

}
