-- =====================================================================
-- ITSM 站内信模板（设计文档 §6.6：四个模板）
--
-- 说明：
-- 1. Task 12 负责把本文件内容并入 `sql/mysql/ruoyi-vue-pro.sql`（或初始化脚本）；
-- 2. `params` 必须与代码里实际传入的模板参数完全一致（基座 NotifySendServiceImpl
--    #validateTemplateParams 会校验模板声明的参数一个都不能缺）：
--      itsm_ticket_assigned  → TicketNotifyServiceImpl#notifyTicketAssigned
--      itsm_ticket_rejected  → TicketNotifyServiceImpl#notifyTicketRejected
--      itsm_sla_warning      → SlaNotifierImpl#buildTemplateParams（level=warning）
--      itsm_sla_overdue      → SlaNotifierImpl#buildTemplateParams（level=overdue）
--    契约由 `TicketNotifyTemplateSqlTest` 守护（代码参数 vs SQL 声明逐个比对）。
-- 3. 模板内容里的 {xxx} 占位符由基座 NotifyTemplateService#formatNotifyTemplateContent 渲染；
-- 4. `type` 用基座字典 system_notify_template_type：1 通知公告 / 2 系统消息（这里统一用 2）；
-- 5. `status` 0 开启 / 1 关闭（与其他 seed 数据一致）；
-- 6. 每个模板一条 INSERT，便于人工核对与重复执行（如已存在会因唯一性约束报错，按需改成
--    `INSERT ... ON DUPLICATE KEY UPDATE` 或先 DELETE 再 INSERT）。
-- =====================================================================

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
VALUES ('工单已分派', 'itsm_ticket_assigned', 'ITSM 工单',
        '您有一个新工单【{ticketNo}】{title}（优先级：{priorityName}）已被分派给您，请及时处理。',
        2, '["ticketId","ticketNo","title","priority","priorityName"]', 0,
        'ITSM 工单被分派通知处理人', '1', NOW(), '1', NOW(), b'0');

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
VALUES ('工单被退回', 'itsm_ticket_rejected', 'ITSM 工单',
        '工单【{ticketNo}】{title}（优先级：{priorityName}）被退回，原因：{reason}。请重新处理。',
        2, '["ticketId","ticketNo","title","priority","priorityName","reason"]', 0,
        'ITSM 工单被退回通知处理人/提交人', '1', NOW(), '1', NOW(), b'0');

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
VALUES ('工单 SLA 即将超时', 'itsm_sla_warning', 'ITSM 工单',
        '工单【{ticketNo}】{title} 即将超过 SLA 时限（应完成时间：{slaDueTime}），请尽快处理。',
        2, '["ticketId","ticketNo","title","priority","slaDueTime","level"]', 0,
        'ITSM SLA 预警通知处理人及部门负责人', '1', NOW(), '1', NOW(), b'0');

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
VALUES ('工单 SLA 已超时', 'itsm_sla_overdue', 'ITSM 工单',
        '工单【{ticketNo}】{title} 已超过 SLA 时限（应完成时间：{slaDueTime}），请立即处理。',
        2, '["ticketId","ticketNo","title","priority","slaDueTime","level"]', 0,
        'ITSM SLA 超时通知处理人及部门负责人', '1', NOW(), '1', NOW(), b'0');
