-- =====================================================================
-- ITSM 运维工单平台 —— MySQL 8 初始化脚本（自研模块 yudao-module-itsm）
-- =====================================================================
--
-- 一、这是什么
--   本脚本是「自研部分」的全部数据库落地内容，共 4 块：
--     1) 6 张业务表 DDL（itsm_ticket / itsm_ticket_category / itsm_sla_rule /
--        itsm_ticket_comment / itsm_ticket_attachment / itsm_ticket_flow_log）
--     2) 4 个站内信模板（工单已分派 / 工单被退回 / SLA 即将超时 / SLA 已超时）
--     3) 菜单 + 权限（1 个目录 + 3 个菜单 + 7 个按钮）及授权给租户 1 的 super_admin 角色（role_id = 1）
--     4) 定时任务（infra_job）：SLA 扫描（默认开启）、ES 全量同步（默认暂停）
--
--   基座自带的表与种子数据不在这里（不要改 sql/mysql/ruoyi-vue-pro.sql），
--   BPMN 流程定义也不在这里：yudao-module-itsm 的 TicketFlowDefinitionInitializer
--   会在应用启动时按租户幂等部署 bpmn/itsm_ticket_flow.bpmn20.xml。
--
-- 二、怎么执行
--   前置：已执行 sql/mysql/ruoyi-vue-pro.sql（基座表 + 种子数据）、
--         sql/mysql/quartz.sql（Quartz 的 QRTZ_* 表，local profile 用 JDBC JobStore，必须有）
--
--   mysql -u root -p -e "CREATE DATABASE IF NOT EXISTS \`ruoyi-vue-pro\`
--       DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
--   mysql -u root -p ruoyi-vue-pro < sql/mysql/ruoyi-vue-pro.sql
--   mysql -u root -p ruoyi-vue-pro < sql/mysql/quartz.sql
--   mysql -u root -p ruoyi-vue-pro < sql/mysql/itsm.sql      -- 本脚本，最后执行
--
-- 三、幂等性（重要）
--   本脚本可以重复执行：
--     · 建表用 CREATE TABLE IF NOT EXISTS；
--     · 模板 / 菜单 / 角色菜单 / 定时任务全部用
--       INSERT ... SELECT ... FROM DUAL WHERE NOT EXISTS (...)，重复执行不会插入重复行，
--       也不会覆盖已有行（手工改过的模板内容、菜单名称保持不变）。
--   仍未覆盖的边界：若两个人**同时**执行本脚本，MySQL 没有唯一键兜底的地方（菜单、模板）有极小概率插重；
--   本脚本面向「初始化 / 手工重跑」，不做并发保护。
--
-- 四、验证情况
--   已在真实 MySQL 8.4.4（Windows，mysql 8.4.4 / mysqld 8.4.4）上验证：
--     · 全新库依次导入 ruoyi-vue-pro.sql → quartz.sql → itsm.sql，全部语句无错误；
--     · 重复执行 itsm.sql 第二次，6 张表行数、4 个模板、11 条菜单、11 条角色菜单、2 条定时任务数量不变；
--     · 断言 7 个权限字符串都能在 system_menu 上查到，且 role_id = 1 / tenant_id = 1 有对应 system_role_menu；
--     · 在默认 sql_mode（含 ONLY_FULL_GROUP_BY）下跑了 TicketMapper 里全部报表 / 延迟关联 / SLA 候选 SQL，
--       并验证 itsm_sla_rule 的唯一键（未删除重复 → 1062；逻辑删除后可重建）；
--   说明：MySQL 8.0 与 8.4 在这些语法（IF NOT EXISTS / 生成列 / 虚拟列索引）上一致；
--   8.0.13 之前不支持函数索引，本脚本用的是「虚拟生成列 + 普通索引」写法，兼容 8.0 全系列。
--
-- 五、租户与套餐
--   租户 1（芋道源码）是系统租户，system_tenant.package_id = 0，不受「租户套餐」限制，因此只需给
--   role_id = 1（super_admin）授权即可。其它租户（如 121 / 122 / 166）用的是 111 / 114 套餐，
--   若要让他们也看到 ITSM 菜单，需要把 26000~26016 追加进 system_tenant_package.menu_ids
--   （基座「租户套餐」界面维护，或手工改 JSON 数组），本脚本不代劳。
--
-- 六、执行完还要做的一件事
--   infra_job 只是「任务配置」，Quartz 里的调度计划（QRTZ_* 表）不会因为插了 infra_job 就自动出现。
--   应用启动后调用一次基座接口 POST /admin-api/infra/job/sync（权限 infra:job:create），
--   或在管理端「基础设施 → 定时任务」里编辑并保存一次，SLA 扫描任务才会真正被 Quartz 调度。
-- =====================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 业务表 DDL
--    与 yudao-module-itsm/src/test/resources/sql/create_tables.sql（H2）字段保持一致；
--    审计列（creator / create_time / updater / update_time / deleted / tenant_id）遵循芋道规范，
--    deleted 用 bit(1) 是为了匹配 MyBatis-Plus 的逻辑删除（logic-delete-value=1 / not-delete-value=0）。
-- ---------------------------------------------------------------------

-- 1.1 工单主表
CREATE TABLE IF NOT EXISTS `itsm_ticket`
(
    `id`                  bigint       NOT NULL AUTO_INCREMENT COMMENT '工单编号',
    `ticket_no`           varchar(64)  NOT NULL COMMENT '工单号（业务唯一，如 T202612260001）',
    `title`               varchar(255) NOT NULL DEFAULT '' COMMENT '标题',
    `content`             text         NULL COMMENT '描述',
    `category_id`         bigint       NULL DEFAULT NULL COMMENT '分类编号',
    `priority`            tinyint      NOT NULL DEFAULT 0 COMMENT '优先级：1 低 / 2 中 / 3 高 / 4 紧急',
    `status`              tinyint      NOT NULL DEFAULT 0 COMMENT '状态（Flowable 的投影）：0 新建 / 1 已分配 / 2 处理中 / 3 待验收 / 4 已关闭',
    `reporter_id`         bigint       NOT NULL DEFAULT 0 COMMENT '提交人编号',
    `reporter_dept_id`    bigint       NULL DEFAULT NULL COMMENT '提交人部门编号（建单时快照，用于「我部门」数据权限）',
    `assignee_id`         bigint       NULL DEFAULT NULL COMMENT '处理人编号',
    `process_instance_id` varchar(64)  NULL DEFAULT NULL COMMENT 'Flowable 流程实例编号',
    `sla_due_time`        datetime     NULL DEFAULT NULL COMMENT '应完成时间（SLA 截止时间）',
    `sla_status`          tinyint      NOT NULL DEFAULT 0 COMMENT 'SLA 状态：0 正常 / 1 即将超时 / 2 已超时',
    `accepted_time`       datetime     NULL DEFAULT NULL COMMENT '接单时间（1 已分配 → 2 处理中）',
    `resolved_time`       datetime     NULL DEFAULT NULL COMMENT '解决时间（SLA 按解决停表）',
    `closed_time`         datetime     NULL DEFAULT NULL COMMENT '关闭时间',
    `creator`             varchar(64)  NULL DEFAULT '' COMMENT '创建者',
    `create_time`         datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updater`             varchar(64)  NULL DEFAULT '' COMMENT '更新者',
    `update_time`         datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`             bit(1)       NOT NULL DEFAULT b'0' COMMENT '是否删除',
    `tenant_id`           bigint       NOT NULL DEFAULT 0 COMMENT '租户编号',
    PRIMARY KEY (`id`) USING BTREE,
    -- 工单号全局唯一（生成时跨租户取当日最大序号，见 TicketServiceImpl#generateTicketNo）
    UNIQUE KEY `uk_ticket_no` (`ticket_no`) USING BTREE,
    -- 列表 / 报表的「状态 + 优先级」组合过滤
    KEY `idx_status_priority` (`status`, `priority`) USING BTREE,
    -- 「我处理的」数据权限与按处理人排行
    KEY `idx_assignee` (`assignee_id`) USING BTREE,
    -- 租户 + 状态（列表默认过滤）
    KEY `idx_tenant_status` (`tenant_id`, `status`) USING BTREE,
    -- SLA 扫描的范围查询（sla_due_time < now / between）
    KEY `idx_sla_due_time` (`sla_due_time`) USING BTREE,
    -- 流程实例反查工单（TicketFlowListener 按 processInstanceId 定位工单）
    KEY `idx_process_instance_id` (`process_instance_id`) USING BTREE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT = 'ITSM 工单表';

-- 1.2 工单分类（树）
CREATE TABLE IF NOT EXISTS `itsm_ticket_category`
(
    `id`          bigint      NOT NULL AUTO_INCREMENT COMMENT '分类编号',
    `name`        varchar(100) NOT NULL DEFAULT '' COMMENT '分类名称',
    `parent_id`   bigint      NOT NULL DEFAULT 0 COMMENT '父分类编号，0 表示根',
    `sort`        int         NOT NULL DEFAULT 0 COMMENT '显示顺序',
    `creator`     varchar(64) NULL DEFAULT '' COMMENT '创建者',
    `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updater`     varchar(64) NULL DEFAULT '' COMMENT '更新者',
    `update_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     bit(1)      NOT NULL DEFAULT b'0' COMMENT '是否删除',
    `tenant_id`   bigint      NOT NULL DEFAULT 0 COMMENT '租户编号',
    PRIMARY KEY (`id`) USING BTREE,
    KEY `idx_tenant_parent` (`tenant_id`, `parent_id`) USING BTREE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT = 'ITSM 工单分类表';

-- 1.3 SLA 规则：分类 + 优先级 → 解决时限 + 预警提前量
--
-- 唯一性说明（为什么不是直接 UNIQUE (tenant_id, category_id, priority)）：
--   SlaRuleDO 继承 TenantBaseDO，删除是**逻辑删除**（deleted = 1）。若唯一键不含「未删除」语义，
--   「删掉规则 A → 再建一条同分类 + 同优先级的规则」会撞 1062 Duplicate entry，
--   用户在管理端的正常操作直接报 500。
--   MySQL 8 没有部分索引（partial index），所以这里用「虚拟生成列」实现「只对未删除行唯一」：
--      deleted = 1 → active_priority 为 NULL，唯一索引允许多个 NULL，删除的行不参与唯一性；
--      deleted = 0 → active_priority = priority，未删除行参与唯一性。
--   并发建规则时由数据库兜底（Service 层 validateSlaRuleUnique 只挡住「先后」的重复，挡不住并发）。
--   注意：H2 测试建表脚本没有这一列 / 这个索引（H2 不参与本脚本），单测不依赖它。
CREATE TABLE IF NOT EXISTS `itsm_sla_rule`
(
    `id`                  bigint      NOT NULL AUTO_INCREMENT COMMENT '规则编号',
    `category_id`         bigint      NOT NULL DEFAULT 0 COMMENT '分类编号',
    `priority`            tinyint     NOT NULL DEFAULT 0 COMMENT '优先级：1 低 / 2 中 / 3 高 / 4 紧急',
    `duration_minutes`    int         NOT NULL DEFAULT 0 COMMENT '解决时限（分钟）：建单后多少分钟内应解决',
    `warn_minutes_before` int         NOT NULL DEFAULT 0 COMMENT '预警提前量（分钟）：到期前多少分钟标记即将超时',
    `active_priority`     tinyint     GENERATED ALWAYS AS (IF(`deleted` = b'1', NULL, `priority`)) VIRTUAL
        COMMENT '唯一索引辅助列：逻辑删除后为 NULL，避免已删除规则阻塞同 (分类, 优先级) 重建',
    `creator`             varchar(64) NULL DEFAULT '' COMMENT '创建者',
    `create_time`         datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updater`             varchar(64) NULL DEFAULT '' COMMENT '更新者',
    `update_time`         datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`             bit(1)      NOT NULL DEFAULT b'0' COMMENT '是否删除',
    `tenant_id`           bigint      NOT NULL DEFAULT 0 COMMENT '租户编号',
    PRIMARY KEY (`id`) USING BTREE,
    UNIQUE KEY `uk_sla_rule_tenant_category_priority` (`tenant_id`, `category_id`, `active_priority`) USING BTREE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT = 'ITSM SLA 规则表';

-- 1.4 工单评论（表在，接口未实现，见 README「已知限制」）
CREATE TABLE IF NOT EXISTS `itsm_ticket_comment`
(
    `id`          bigint      NOT NULL AUTO_INCREMENT COMMENT '评论编号',
    `ticket_id`   bigint      NOT NULL COMMENT '工单编号',
    `user_id`     bigint      NOT NULL DEFAULT 0 COMMENT '评论人编号',
    `content`     text        NULL COMMENT '评论内容',
    `type`        tinyint     NOT NULL DEFAULT 0 COMMENT '类型：0 评论 / 1 回复',
    `creator`     varchar(64) NULL DEFAULT '' COMMENT '创建者',
    `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updater`     varchar(64) NULL DEFAULT '' COMMENT '更新者',
    `update_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     bit(1)      NOT NULL DEFAULT b'0' COMMENT '是否删除',
    `tenant_id`   bigint      NOT NULL DEFAULT 0 COMMENT '租户编号',
    PRIMARY KEY (`id`) USING BTREE,
    KEY `idx_ticket_id` (`ticket_id`) USING BTREE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT = 'ITSM 工单评论表';

-- 1.5 工单附件（表在，接口未实现，见 README「已知限制」）
CREATE TABLE IF NOT EXISTS `itsm_ticket_attachment`
(
    `id`          bigint       NOT NULL AUTO_INCREMENT COMMENT '附件编号',
    `ticket_id`   bigint       NOT NULL COMMENT '工单编号',
    `file_url`    varchar(512) NOT NULL DEFAULT '' COMMENT '文件地址',
    `file_name`   varchar(255) NOT NULL DEFAULT '' COMMENT '文件名',
    `size`        bigint       NOT NULL DEFAULT 0 COMMENT '文件大小（字节）',
    `creator`     varchar(64)  NULL DEFAULT '' COMMENT '创建者',
    `create_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updater`     varchar(64)  NULL DEFAULT '' COMMENT '更新者',
    `update_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     bit(1)       NOT NULL DEFAULT b'0' COMMENT '是否删除',
    `tenant_id`   bigint       NOT NULL DEFAULT 0 COMMENT '租户编号',
    PRIMARY KEY (`id`) USING BTREE,
    KEY `idx_ticket_id` (`ticket_id`) USING BTREE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT = 'ITSM 工单附件表';

-- 1.6 工单流转日志（表在，接口未实现，见 README「已知限制」）
CREATE TABLE IF NOT EXISTS `itsm_ticket_flow_log`
(
    `id`          bigint       NOT NULL AUTO_INCREMENT COMMENT '日志编号',
    `ticket_id`   bigint       NOT NULL COMMENT '工单编号',
    `from_status` tinyint      NULL DEFAULT NULL COMMENT '原状态（0..4）',
    `to_status`   tinyint      NOT NULL DEFAULT 0 COMMENT '新状态（0..4）',
    `operator`    bigint       NULL DEFAULT NULL COMMENT '操作人编号',
    `comment`     varchar(512) NULL DEFAULT NULL COMMENT '备注 / 原因',
    `creator`     varchar(64)  NULL DEFAULT '' COMMENT '创建者',
    `create_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updater`     varchar(64)  NULL DEFAULT '' COMMENT '更新者',
    `update_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`     bit(1)       NOT NULL DEFAULT b'0' COMMENT '是否删除',
    `tenant_id`   bigint       NOT NULL DEFAULT 0 COMMENT '租户编号',
    PRIMARY KEY (`id`) USING BTREE,
    KEY `idx_ticket_id` (`ticket_id`) USING BTREE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT = 'ITSM 工单流转日志表';

-- ---------------------------------------------------------------------
-- 2. 站内信模板（4 个）
--
--    与 yudao-module-itsm/src/main/resources/sql/itsm_notify_template.sql 内容一致，
--    唯一差别：NOT EXISTS 里多加了 `deleted` = b'0'，避免「模板被逻辑删除过」时重新初始化脚本
--    误以为模板已存在而跳过（基座 system_notify_template 只有主键，code 上没有唯一约束）。
--    params 必须与代码实际传入的参数一致（基座 NotifySendServiceImpl#validateTemplateParams 会校验），
--    契约由 TicketNotifyTemplateSqlTest 守护。
-- ---------------------------------------------------------------------

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT '工单已分派', 'itsm_ticket_assigned', 'ITSM 工单',
       '您有一个新工单【{ticketNo}】{title}（优先级：{priorityName}）已被分派给您，请及时处理。',
       2, '["ticketId","ticketNo","title","priority","priorityName"]', 0,
       'ITSM 工单被分派通知处理人', '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_notify_template` WHERE `code` = 'itsm_ticket_assigned' AND `deleted` = b'0');

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT '工单被退回', 'itsm_ticket_rejected', 'ITSM 工单',
       '工单【{ticketNo}】{title}（优先级：{priorityName}）被退回，原因：{reason}。请重新处理。',
       2, '["ticketId","ticketNo","title","priority","priorityName","reason"]', 0,
       'ITSM 工单被退回通知处理人/提交人', '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_notify_template` WHERE `code` = 'itsm_ticket_rejected' AND `deleted` = b'0');

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT '工单 SLA 即将超时', 'itsm_sla_warning', 'ITSM 工单',
       '工单【{ticketNo}】{title} 即将超过 SLA 时限（应完成时间：{slaDueTime}），请尽快处理。',
       2, '["ticketId","ticketNo","title","priority","slaDueTime","level"]', 0,
       'ITSM SLA 预警通知处理人及部门负责人', '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_notify_template` WHERE `code` = 'itsm_sla_warning' AND `deleted` = b'0');

INSERT INTO `system_notify_template`
(`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT '工单 SLA 已超时', 'itsm_sla_overdue', 'ITSM 工单',
       '工单【{ticketNo}】{title} 已超过 SLA 时限（应完成时间：{slaDueTime}），请立即处理。',
       2, '["ticketId","ticketNo","title","priority","slaDueTime","level"]', 0,
       'ITSM SLA 超时通知处理人及部门负责人', '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_notify_template` WHERE `code` = 'itsm_sla_overdue' AND `deleted` = b'0');

-- ---------------------------------------------------------------------
-- 3. 菜单 + 权限
--
--    权限字符串与代码里 @PreAuthorize 的 7 个完全一致（grep 校验）：
--      itsm:ticket:query / itsm:ticket:create / itsm:ticket:update
--      itsm:report:query / itsm:report:export
--      itsm:sla:query   / itsm:sla:update
--
--    注意 1：基座 PermissionServiceImpl#hasAnyPermissions 对 super_admin 有「情况二」兜底，
--    所以 role_id = 1 即使不授权也能过权限校验；这里的 role_menu 是为了
--      (a) 管理端「/system/auth/get-permission-info」能返回 ITSM 菜单树（前端按菜单渲染）；
--      (b) 将来给普通角色（如「运维工程师」）授权时，菜单节点已经存在，可直接勾选。
--    注意 2：菜单 id 用 26000 ~ 26016（基座最大 25659，留足间隙）；system_menu 无 tenant_id 列（全局表）。
--    注意 3：前端未包含在本次交付里，component / component_name 按芋道命名习惯预填，
--            只影响管理端菜单渲染，不影响后端接口。
-- ---------------------------------------------------------------------

START TRANSACTION;

-- 3.1 目录：ITSM 工单
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26000, 'ITSM 工单', '', 1, 60, 0, '/itsm', 'ep:tickets', NULL, NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26000);

-- 3.2 菜单：工单管理
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26001, '工单管理', '', 2, 1, 26000, 'ticket', 'ep:document', 'itsm/ticket/index', 'ItsmTicket', 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26001);

-- 3.3 菜单：报表
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26002, '报表', '', 2, 2, 26000, 'report', 'ep:data-analysis', 'itsm/report/index', 'ItsmReport', 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26002);

-- 3.4 菜单：SLA 规则
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26003, 'SLA 规则', '', 2, 3, 26000, 'sla', 'ep:timer', 'itsm/sla/index', 'ItsmSla', 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26003);

-- 3.5 按钮：工单查询
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26010, '工单查询', 'itsm:ticket:query', 3, 1, 26001, '', '', '', NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26010);

-- 3.6 按钮：工单创建
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26011, '工单创建', 'itsm:ticket:create', 3, 2, 26001, '', '', '', NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26011);

-- 3.7 按钮：工单流转（分派 / 接单 / 处理完成 / 验收 / 两种驳回 + 状态 CAS 更新）
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26012, '工单流转', 'itsm:ticket:update', 3, 3, 26001, '', '', '', NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26012);

-- 3.8 按钮：报表查询
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26013, '报表查询', 'itsm:report:query', 3, 1, 26002, '', '', '', NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26013);

-- 3.9 按钮：报表导出
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26014, '报表导出', 'itsm:report:export', 3, 2, 26002, '', '', '', NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26014);

-- 3.10 按钮：SLA 规则查询
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26015, 'SLA 规则查询', 'itsm:sla:query', 3, 1, 26003, '', '', '', NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26015);

-- 3.11 按钮：SLA 规则维护
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`,
                           `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`,
                           `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 26016, 'SLA 规则维护', 'itsm:sla:update', 3, 2, 26003, '', '', '', NULL, 0, b'1', b'1', b'1',
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_menu` WHERE `id` = 26016);

-- 3.12 授权：租户 1 的超级管理员角色（role_id = 1, tenant_id = 1）
--      防重条件是 (role_id, menu_id, tenant_id)，而不是 id —— 管理员可能已经在界面上勾选过这些菜单，
--      此时不应再插一条重复关联（重复关联会让权限缓存里出现重复 roleId，虽然无害但不干净）。
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14000, 1, 26000, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26000 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14001, 1, 26001, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26001 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14002, 1, 26002, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26002 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14003, 1, 26003, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26003 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14004, 1, 26010, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26010 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14005, 1, 26011, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26011 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14006, 1, 26012, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26012 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14007, 1, 26013, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26013 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14008, 1, 26014, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26014 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14009, 1, 26015, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26015 AND `tenant_id` = 1 AND `deleted` = b'0');
INSERT INTO `system_role_menu` (`id`, `role_id`, `menu_id`, `creator`, `create_time`, `updater`, `update_time`, `deleted`, `tenant_id`)
SELECT 14010, 1, 26016, '1', NOW(), '1', NOW(), b'0', 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_role_menu` WHERE `role_id` = 1 AND `menu_id` = 26016 AND `tenant_id` = 1 AND `deleted` = b'0');

-- ---------------------------------------------------------------------
-- 4. 定时任务（infra_job）
--
--    handler_name = Spring Bean 名（基座 JobHandlerInvoker 按 bean 名取 JobHandler）：
--      slaScanJob      → SlaScanJob      : 每分钟扫一次 SLA（status = 1 NORMAL 开启）
--      ticketEsSyncJob → TicketEsSyncJob : ES 全量同步兜底，只有 search.mode=elasticsearch 时才装配该 Bean
--                        默认 status = 2 STOP（暂停）：db 模式没有该 Bean，开着只会每次执行都报
--                        「NoSuchBeanDefinition」，所以默认暂停
--    infra_job 没有 tenant_id 列（任务全局），多租户由 SlaScanJob 上的 @TenantJob 逐个租户执行。
--    注意：插了 infra_job 不等于进了 Quartz，应用启动后还要 POST /infra/job/sync（见文件头第六节）。
-- ---------------------------------------------------------------------

INSERT INTO `infra_job` (`id`, `name`, `status`, `handler_name`, `handler_param`, `cron_expression`,
                         `retry_count`, `retry_interval`, `monitor_timeout`,
                         `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 12930, 'ITSM SLA 扫描', 1, 'slaScanJob', NULL, '0 */1 * * * ?', 0, 0, 0,
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `infra_job` WHERE `handler_name` = 'slaScanJob' AND `deleted` = b'0');

INSERT INTO `infra_job` (`id`, `name`, `status`, `handler_name`, `handler_param`, `cron_expression`,
                         `retry_count`, `retry_interval`, `monitor_timeout`,
                         `creator`, `create_time`, `updater`, `update_time`, `deleted`)
SELECT 12931, 'ITSM ES 全量同步', 2, 'ticketEsSyncJob', NULL, '0 0/5 * * * ?', 0, 0, 0,
       '1', NOW(), '1', NOW(), b'0'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `infra_job` WHERE `handler_name` = 'ticketEsSyncJob' AND `deleted` = b'0');

COMMIT;
