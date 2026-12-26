# ITSM 运维工单平台 · 设计文档

- 日期：2026-12-26
- 状态：待批准
- 定位：校招 Java 后端简历项目（与 ModelGate 互补：ModelGate 是「网关 / 深度」，这是「业务 + 工作流 / 广度」）
- 输入：`C:\Users\xly18\Desktop\ITSM-实施文档-芋道版.md`（实施文档）
- 基座：`YunaiV/ruoyi-vue-pro`，分支 `master-jdk17`（`2026.11-SNAPSHOT`，JDK 17 / Spring Boot 3.5.16 / Flowable 8.0.0）

> 本文档修正了实施文档里几处与基座实际代码不符的地方（见 §1.1），并拆清了「可开关」的边界（见 §4）。

---

## 1. 意图（为什么做它）

简历上已有两个项目（星矩学院：业务广度；AgentVerse：AI 应用）和 ModelGate（网关深度）。
这个项目要补的是**业务纵深**：工单系统天然覆盖「流程引擎 + SLA 计时 + 全文搜索 + 异步通知 + 报表 + 权限」，
是校招 JD 关键词密度最高的一类业务系统（12+ 关键词：Flowable、SLA、MQ、ES、Redis、RBAC、数据权限、
定时任务、WebSocket、分页优化、幂等、多租户）。

**核心原则**：通用能力用基座，复杂业务自己写。**底座能提供的（幂等、限流、锁、多租户、RBAC）
一律用底座，不重复造**；自研的只有底座没有的业务逻辑（工单状态投影、SLA、搜索适配、缓存击穿、
延迟关联、CAS 更新）。README 里必须有一节明确写清「哪些是基座的，哪些是自研的」——
这是面试官问到的第一个问题，也是这个项目最大的风险（「这是芋道自带的」）。

---

## 2. 目标与非目标

### 目标

1. 一个**跑得起来**的工单平台：能登录、能创建工单、能走完「提交 → 分派 → 处理 → 验收 → 关闭」、能看 SLA、能搜、能看报表
2. 自研部分集中在 `yudao-module-itsm`：工单业务、SLA、搜索适配、通知、报表
3. 面试可讲：每个设计点都能说出「为什么这么做、不这么做会怎样」
4. `docker-compose` 一键起（MySQL + Redis + 后端）；ES / RabbitMQ **可开关**，默认不依赖

### 非目标（明确不做）

- 不做 IM / 客服会话 / 知识库 / 资产台账
- 不做多语言、审批流的可视化编辑器（用基座 BPM 的即可）
- 不追求 UI 精细度（基座自带的管理端够用）
- 不写自己造的权限体系（用基座 system 模块）
- 不做压测报告之外的性能优化

### 反目标（做出来就算失败）

- **两套状态机打架**：工单表的 `status` 和 Flowable 的任务状态各说各话
- **可开关变成两套半成品**：ES/MQ 开关打开和关闭都不对
- **README 说不清哪些是自研的**
- 只能在一台机器上跑、别人 clone 下来起不来

### 广度从哪里来（JD 关键词 → 覆盖它的地方）

**原则：底座提供的能力就用底座，不重复造。** 这张表标清楚每一条**谁在承重**——
「自研」= 我自己写的代码路径，「底座」= 配置后直接可用（不算自研，简历上只能如实说「用了基座」）。

| JD 关键词 | 谁在承重 | 说明 |
|---|---|---|
| 工作流引擎 / Flowable | 引擎=底座；**流程定义 + 状态投影监听器 + 接单动作=自研** | 自研那部分在 `yudao-module-itsm` |
| SLA | **自研** | 双计时口径 + 扫描 + 通知 + 部门负责人解析 |
| 全文搜索 | 框架=底座（ES starter）；**双实现 + 开关=自研** | `TicketSearchService` |
| MQ 异步 | 通道=底座（`RedisMQTemplate` / RabbitMQ）；**事件设计 + 消费者=自研** | `gateway.itsm.mq.mode` 三选一 |
| Redis 缓存 | **自研** | 详情缓存 + 击穿保护 + 写时删 key |
| RBAC | **底座**（`system` 模块） | 不重复写；只在它上面挂菜单/权限 |
| 数据权限 | 框架=底座（`@DataPermission`）；**三级可见范围的规则=自研** | 自定义 `DataPermissionRule`（OR 条件） |
| 多租户 | **底座**（`TenantBaseDO` + `@TenantIgnore`） | 工单表带 `tenant_id` 即可 |
| 定时任务 | 容器=底座（Quartz `JobHandler`）；**扫描逻辑=自研** | |
| 分页优化 | 分页封装=底座；**延迟关联 SQL=自研** | 自写 Mapper 查询 |
| **幂等** | **底座**（`@Idempotent` 注解 + `IdempotentRedisDAO`） | **不自己写 SETNX**；用底座注解 + 选 key resolver |
| 并发控制 | **自研** | CAS 条件更新（`WHERE status = ?`）——这是防御并发改乱状态，不是幂等 |
| 报表 | Excel 封装=底座（EasyExcel）；**统计 SQL + 导出列=自研** | |
| SSE | **底座**（`SseController` / `SseSenderApi`） | 可选，不自己起 WebSocket |
| 缓存一致性 | **自研** | 写时删 key + 短 TTL |

**「自研」= 有一段自己能讲清取舍的代码；「底座」= 配置后用。** 不要给自己写的东西贴「用了 XX 技术」的标签，
也别把底座的功劳写成自己的——**面试官一问就穿**。README 必须有一节「哪些是基座的、哪些是自研的」。

---

## 3. 基座事实（实测）

实施文档 2026-12-26 已核对，本次再次验证（`C:\Users\xly18\AppData\Local\Temp\opencode\yudao-ref`）：

| 项 | 值 |
|---|---|
| 仓库 / 分支 | `YunaiV/ruoyi-vue-pro` / `master-jdk17` |
| 版本 | `2026.11-SNAPSHOT` |
| JDK / Spring Boot | 17 / 3.5.16 |
| 协议 | MIT |
| 参考副本体积 | 109.7 MB（depth 1） |
| 保留模块 | `yudao-framework`、`yudao-server`、`yudao-module-system`、`yudao-module-infra` + 新建 `yudao-module-itsm` |
| **要启用的模块** | `yudao-module-bpm`（**pom.xml 里当前是注释掉的**，必须取消注释） |

### 3.1 与实施文档不符 / 需要修正的点

| 实施文档说 | 实际 | 影响 |
|---|---|---|
| 「Fork 芋道，只保留 framework/system/bpm/infra + 前端」 | `master` 是 Spring Boot 2.7 + JDK 8；**必须用 `master-jdk17` 分支** | 技术栈写 Java 17 + Boot 3 就只能是这个分支 |
| 「`yudao-module-bpm` 是保留的」 | `master-jdk17` 的 `pom.xml` 里 **bpm 是注释掉的**，要取消注释 | 第一步就得动 pom（属于基座配置，不算改基座源码） |
| 「用 XXL-JOB / Quartz」 | 基座自带 `yudao-spring-boot-starter-job`（**Quartz**，`JobHandler` + `JobHandlerInvoker`，按 **bean 名**取 handler，`@DisallowConcurrentExecution`） | SLA 定时任务用基座 Quartz：实现 `JobHandler`，在 infra 的「定时任务」界面配 cron |
| 「自己写分布式锁或 Redis SETNX」 | 基座自带 **Redisson**（`RedissonClient` 可用），且 Quartz 的 `@DisallowConcurrentExecution` 已防并发 | 用 Redisson 的 `RLock`，不自己写 SETNX |
| 「自己写 ES 同步」 | 基座有 `yudao-spring-boot-starter-elasticsearch`（**Easy-ES**，`@EsMapperScan` 扫 `*.dal.es`） | 用基座的 starter；但「可开关」下它是可选的 |
| 「MQ 用 RabbitMQ」 | 基座 `yudao-spring-boot-starter-mq` 同时有 **RabbitMQ** 和 **Redis Streams**（有消费者组 + pending 重发 + 分布式锁） | Redis MQ 不需要新容器，是「可开关」的天然默认 |

### 3.2 BPM 关键类（实测存在，且不是接口）

| 类 | 形状 | 用途 |
|---|---|---|
| `BpmTaskEventListener` | `@Component class ... extends AbstractFlowableEngineEventListener` | 监听 `TASK_CREATED` / `TASK_ASSIGNED` / `TASK_COMPLETED` / `ACTIVITY_CANCELLED` / `TIMER_FIRED` |
| `BpmProcessInstanceEventListener` | 同上 | 流程实例事件 |
| `BpmTaskUpdateService` | 接口 | `approveTask` / `rejectTask` / `transferTask` / `returnTask` / `delegateTask` / `createSignTask` / `deleteSignTask` / `copyTask` / `withdrawTask` |
| `BpmTaskQueryService` | 接口 | 任务查询 |
| `BpmProcessInstanceService` | 接口 | 创建流程实例 |

**不要实现同名接口**（它是抽象类），要自己写一个 `FlowableEventListener` 组件（比如 `TicketFlowListener`）
或在 BPMN 节点上挂监听器。

### 3.3 前端

`yudaocode/yudao-ui-admin-vue3`（Vue 3 + Element Plus）。**本次不包含前端**（见 §4 的范围）——
后端接口 + 基座自带的管理端（如果起得来）就够了；前端二次开发不在 4 周内。

---

## 4. 范围与「可开关」的边界

### 4.1 四周里程碑（同实施文档，细节见 §8）

| 周 | 内容 | 验收 |
|---|---|---|
| M1 | 基座跑通 + 新建 `yudao-module-itsm` + 工单表 + CRUD | 能登录、能建工单、能列表 |
| M2 | Flowable 流程 + 监听器回写 + 分派/处理/验收接口 + 通知 | 一个工单走完「提交→分派→处理→验收→关闭」 |
| M3 | SLA 定时任务 + 搜索 | 超时工单被标记并通知；能搜到工单 |
| M4 | 报表 + `docker-compose` + README + 收尾 | 别人 clone 能跑 |

### 4.2 「可开关」= 什么

用户已确认：**ES 和 RabbitMQ 允许「代码完整 + 可开关」**——默认走兜底实现，开关打开才用真组件。

**具体定义**（必须写进 README，否则就是空话）：

| 能力 | 开关 | 关闭时（默认） | 打开时 |
|---|---|---|---|
| 工单搜索 | `gateway.itsm.search.mode` ∈ `db` / `elasticsearch` | MySQL：`title LIKE %kw% OR content LIKE %kw%` + 条件过滤 | ES：IK 分词 + 高亮 + 相关度 |
| 异步事件（工单变更 → 通知 / 索引 / 报表） | `gateway.itsm.mq.mode` ∈ `local` / `redis` / `rabbitmq` | `local`：Spring `ApplicationEventPublisher` 同步发，监听器 `@EventListener` | `redis`：Redis Streams（基座 `RedisMQTemplate`） / `rabbitmq`：RabbitMQ（基座 starter） |

**两条路径都要能跑**（这是「可开关」的代价，不能只做一条）：
- `db` 搜索路径必须有测试；`elasticsearch` 路径在 ES 不可用时要有明确的启动失败信息（不是静默降级）
- `local` 事件路径必须有测试；`redis` 路径在 Redis 不可用时……

> **待定**：`elasticsearch` 和 `rabbitmq` 两条路径**没有真实容器**，只能「代码完整 + 单元测试」。
> 这一点必须在 README 里说清楚，不进简历的"数字"。

### 4.3 范围之外

- 前端不做（基座的管理端不在本次交付内；`yudao-ui-admin-vue3` 不引入）
- 不做压测报告（实施文档 M4 的"压测"改为：用脚本打几个接口，记录数字，不写完整报告）—
  **待用户确认**：4 周里要不要压测？

---

## 5. 数据模型（自研表，都在 `yudao-module-itsm`）

按实施文档 §3 建表，字段以实施文档为准。关键点：

- 所有表带芋道规范列：`creator / create_time / updater / update_time / deleted / tenant_id`
- `itsm_ticket` 的 `status` **是 Flowable 状态的投影**，不是独立状态机（见 §6.3）
- 索引：`uk_ticket_no`、`idx_status_priority`、`idx_assignee`、`idx_tenant_status`、`idx_sla_due_time`

### 5.1 表清单

| 表 | 用途 |
|---|---|
| `itsm_ticket` | 工单主表（含 `process_instance_id`、`sla_due_time`、`sla_status`） |
| `itsm_ticket_category` | 分类（树） |
| `itsm_sla_rule` | SLA 规则：分类 + 优先级 → 时长 + 预警提前量 |
| `itsm_ticket_comment` | 评论 / 回复 |
| `itsm_ticket_attachment` | 附件 |
| `itsm_ticket_flow_log` | 流转日志（谁在什么时间把状态从 A 变成 B） |

### 5.2 状态枚举（`itsm_ticket.status`）

`0 新建 / 1 已分配 / 2 处理中 / 3 待验收 / 4 已关闭`（实施文档原文）

**`sla_status`**：`0 正常 / 1 即将超时 / 2 已超时`

---

## 6. 核心设计决策

### 6.1 流程引擎：Flowable 作为唯一状态权威

**决策**：工单表 `status` 只是投影，由 Flowable 事件监听器回写。Service 里**不写** if-else 状态流转。

**为什么**：工单流转天然是流程（分派、退回、网关、加签）；自己写状态机再叠 Flowable 会两套打架（实施文档 §4.6）。

### 6.2 流程定义（BPMN）

在芋道控制台画（或用基座 BPM 的模型编辑接口）：

```
开始 → 提交 → 管理员分派 → 处理人「接单」→ 处理人处理 ⇄ 退回 → 提交人验收 → 网关：通过 / 驳回
  通过 → 结束；驳回 → 回到处理人
```

流程 key：`itsm_ticket_flow`。流程变量：`ticketId`、`priority`、`categoryId`、`tenantId`。

**「接单」是工单自己的动作，不走 Flowable 节点**（详见 §6.3 的状态投影）：
任务创建 → 工单 `已分配`；处理人点「接单」→ 工单 `处理中`（写 `accepted_time`，不产生 Flowable 任务事件）。

### 6.3 状态投影（监听器 + 接单动作）

**状态机（5 个）**：`0 新建 / 1 已分配 / 2 处理中 / 3 待验收 / 4 已关闭`

**为什么加「接单」**：Flowable 在「处理人处理」节点上只有「任务创建」和「任务完成」两个事件——
没有「开始处理」事件。所以「已分配」和「处理中」之间没有 Flowable 事件可以切换。
加一个「接单」动作（写 `accepted_time`）把两者分开，既保留「已分派但未开工」这个信息，
也让 SLA 的两个计时口径有落点（见 §6.4）。

| Flowable 事件 / 动作 | 工单状态 |
|---|---|
| 创建工单（流程实例启动） | 0 新建 |
| `TASK_CREATED`（分派节点任务） | 1 已分配 |
| **接单**（工单自己的动作，非 Flowable 事件） | 2 处理中 |
| `TASK_CREATED`（验收节点任务，即处理人提交后） | 3 待验收 |
| 网关通过（流程结束） | 4 已关闭 |
| `ACTIVITY_CANCELLED`（退回） | 回 1 已分配 |

**实现**：自己写 `TicketFlowListener implements FlowableEventListener`（**不是**实现 `BpmTaskEventListener`——
那是基座已存在的抽象类）。`TASK_CREATED` 时根据 `taskDefineKey` 判断是「分派节点」还是「验收节点」→ 写对应状态。

**幂等**：按 `processInstanceId + taskDefineKey` 判重（Flowable 可能重放事件），
用 `UPDATE itsm_ticket SET status = ? WHERE id = ? AND status <> ?` 的条件更新防重复。

### 6.4 SLA：Quartz 定时扫描（基座 `JobHandler`）

**计时口径（已定）**：SLA 是「我们多久解决」——**按解决停表**（`resolved_time`），
**待验收期间暂停**（进入 `3 待验收` 时暂停，提交人驳回回到 `2 处理中` 时继续计时）。

- 实现 `JobHandler` 接口（bean 名 = handler 名），在 `yudao-module-infra` 的「定时任务」界面配 cron（每分钟）
- 扫描 `sla_due_time` 索引范围（**排除 `3 待验收` 和 `4 已关闭`**）：
  - 即将超时：`sla_due_time` 在 `[now, now + warn]` 且状态不在（3,4）
  - 已超时：`sla_due_time < now` 且状态不在（3,4）
- **超时动作（已定）**：只改 `sla_status` + 通知处理人及其**部门负责人**（`AdminUserApi` 取 `dept.leaderUserId`），
  **不自动改派**（改派会污染「按处理人排行」的报表口径）
- **防重通知**：底座的 `@Lock4j`（lock4j-redisson，`RedissonClient` 可用）锁住「通知」那一步 +
  Redis 里「已通知」标记（`itsm:sla:notified:{ticketId}:{level}`）——避免重复通知、多实例只触发一次。
  Quartz 的 `@DisallowConcurrentExecution` 已经防了同一实例内并发
- **分批**：`LIMIT` 分批（避免一次扫全部）
- **不做延迟队列**：定时扫描为主；延迟队列是可选增强，时间不够就不做

### 6.5 搜索：可开关

- 接口 `TicketSearchService.search(...)` → 实现按 `gateway.itsm.search.mode` 选
  - `db`（默认）：MyBatis-Plus 条件构造 + `LIKE`
  - `elasticsearch`：Easy-ES 的 `TicketEsDO` + `BaseEsMapper`
- 同步：工单变更发事件（MQ 或本地事件）→ 监听器写 ES；再加「定时全量同步」兜底
- **没有真实 ES**：`elasticsearch` 模式只保证代码与单测；启动时如果 mode=elasticsearch 但连不上 ES，要**启动失败**（fail fast，不静默降级）

### 6.6 通知：可开关的 MQ

- 工单事件 → `ApplicationEventPublisher`（local）/ `RedisMQTemplate`（redis）/ `RabbitTemplate`（rabbitmq）
- 通知渠道：**基座自带站内信**——`NotifySendService.sendSingleNotify(userId, userType, templateCode, params)`，
  另有 `NotifyTemplate` 模板表 + 邮件/短信渠道。**不用自己写通知模型**，用 `templateCode` 定义「工单被分配 / 被退回 / SLA 预警 / SLA 超时」四个模板
- **实时推送**：基座有 SSE（`yudao-module-infra` 的 `SseController` + `SseSenderApi`，
  `yudao-spring-boot-starter-websocket` 里是 `SseMessageSender`，支持 local/redis/kafka/rabbitmq 四种).
  不是传统 WebSocket。**M2 不做实时推送**，站内信落库为主；时间允许再调 `SseSenderApi` 推一条
  （不自己起 WebSocket）

### 6.7 权限与数据权限

- 基座 `yudao-module-system` 的 RBAC + 数据权限（`@DataPermission` 注解，按部门/用户过滤）
- **三级可见范围**（已在设计里定）：
  - 「我的」= 我提交的 **or** 我处理的（`reporter_id = me OR assignee_id = me`）
  - 「我部门」= `reporter_dept_id` 在我部门树内
  - 「全部」= 无限制
- 工单表 **加 `reporter_dept_id`**（建单时快照，不实时 join 用户表——部门调整不应改写历史）
- 基座 `DeptDataPermissionRule` 一张表只能配一个部门列；这里要**自定义 `DataPermissionRule`** 处理
  「reporter 或 assignee 是我」的 OR 条件（基座规则默认是单列）。

### 6.8 多租户

- 基座 `yudao-framework` 的 `@TenantIgnore` / tenant 拦截器；所有自研表带 `tenant_id`

### 6.8.1 缓存（工单详情）——补上的广度项

**为什么**：工单详情是读多写少（列表点进去看），且 join 了分类/用户/附件/评论。每次走 DB 的 N+1 查询很贵。
**做法**（自研，在 `yudao-module-itsm`）：
- `TicketCacheService`：`get(ticketId)` 先查 Redis（key `itsm:ticket:{id}`，TTL 5min），miss 再查 DB 回填
- **击穿保护**：miss 时用底座的 `@Lock4j`（lock4j-redisson）锁住 `itsm:ticket:lock:{id}` 回源，
  拿到锁后**二次检查缓存**（double-check），保证只有一个请求打到 DB；其余等锁或直接返回旧值
- **写时失效**：工单状态变更/评论/分派 → 删 key（不是更新，删了下次读重建，避免脏数据）
- **穿透**：查不到的 id 也缓存一个空值（短 TTL 30s），防恶意刷不存在的 ID
- **一致性**：接受「删除后下一次读可能拿到旧值」（短 TTL 兜底）——工单不是金融数据

> 这条是实施文档 §11 简历 bullet 里点了的（「Redis 缓存工单详情并做击穿保护」），
> 上一版设计漏了，现在补上。

### 6.8.2 列表分页优化（深分页）

**问题**：`SELECT ... FROM itsm_ticket ORDER BY id LIMIT 100000, 20` 在 MySQL 里要扫 100020 行。
**做法**：**延迟关联**（deferred join）——先用覆盖索引把 id 取出来，再按 id 回表：

```sql
SELECT t.* FROM itsm_ticket t
JOIN (SELECT id FROM itsm_ticket WHERE tenant_id = ? AND status = ? ORDER BY id LIMIT ?, ?) sub
  ON t.id = sub.id
```

**另一个**：`WHERE status = ? AND priority = ?` 的复合索引 `idx_status_priority` 已经在表设计里。

### 6.8.3 幂等与并发控制

**幂等：用底座的 `@Idempotent`，不自己写。**

基座 `yudao-spring-boot-starter-protection` 自带 `@Idempotent`（`IdempotentAspect` + `IdempotentRedisDAO`
+ 三种 key resolver：`DefaultIdempotentKeyResolver` / `ExpressionIdempotentKeyResolver` /
`UserIdempotentKeyResolver`）。创建工单接口只要：
- 方法上标 `@Idempotent(keyResolver = ExpressionIdempotentKeyResolver.class, keyExpression = "#req.idempotencyKey", ...)`
- 或者让前端传 `X-Idempotency-Key`，配 `DefaultIdempotentKeyResolver`（按请求参数/头做 key）

**不自己写 Redis SETNX**——那是重复造底座已有的东西。

**并发控制：CAS 条件更新（这个要自己写）**

- 状态更新：`UPDATE itsm_ticket SET status = ? WHERE id = ? AND status = ?` —— 防止「两个人同时点验收」把状态改乱
- 这是防御并发改乱状态，**不是幂等**，底座没有对应注解

**接口限流也用底座的 `@RateLimiter`**（`yudao-spring-boot-starter-protection`，`RateLimiterAspect` +
`RateLimiterRedisDAO`，按 IP / 用户 / 服务节点 / 表达式做 key）。创建工单等高价接口标一个即可，不自己写限流。

**SLA 通知的防重**：`@Lock4j` + 「已通知」标记（§6.4）——这是「同一件事只通知一次」，不是请求幂等

### 6.9 只做管理端（`/admin-api`），不做 `controller/app/`

**已定**：`yudao-module-member` 不在保留模块里，而基座 `/app-api/**` 只认 MEMBER 类型 token。所以：
- 所有接口走 `/admin-api/**`（管理端），用 system 的用户体系
- 不建 `controller/app/`，README 写清「管理端单端」
- 不拉 member 模块回来（多一个模块 = 多一套登录/权限，不值）

### 6.10 ES / RabbitMQ 分支：代码完整 + mock 单测

**已定**（用户确认「可开关」）：`docker-compose` 只起 **MySQL + Redis**。ES / RabbitMQ 分支：
- 代码完整（可编译、可切开关、有对应的 Service 实现）
- 单测覆盖（mock 掉 ES / RabbitTemplate）
- **README 明确写：未经真实 ES / RabbitMQ 联调**
- 启动时如果 `mode=elasticsearch` 但连不上 ES → **fail fast**（启动失败），不静默降级

### 6.11 压测（M4，简化版）

- M4 用脚本打列表接口和搜索接口，记录 QPS / P95，作 README 一个小表
- **不写完整压测报告**（ModelGate 那种五组 + 机器规格 + 复现命令不做；这里是业务系统）

---

## 7. 工程结构（在 `E:\github\我的GitHub项目\itsm`）

```
itsm/
├── pom.xml                ← 从 yudao master-jdk17 复制（父 POM），modules 只留需要的
├── yudao-dependencies/    ← 原样
├── yudao-framework/       ← 原样（只改必要配置）
├── yudao-server/          ← 原样（pom 里加 itsm + bpm 依赖）
├── yudao-module-system/   ← 原样
├── yudao-module-infra/    ← 原样
├── yudao-module-bpm/      ← 原样（pom 里取消注释）
└── yudao-module-itsm/     ← 新建（全部自研）
    ├── api/
    ├── controller/admin/  ← 管理端（不做 controller/app/，见 §6.9）
    ├── convert/
    ├── dal/dataobject/ + dal/mysql/ + dal/es/（可选）
    ├── enums/
    ├── framework/web/
    ├── job/               ← SLA 扫、ES 同步
    ├── mq/                ← 生产者/消费者（local / redis / rabbitmq）
    ├── service/ticket/ sla/ search/ notify/ report/
    └── util/
```

**基座约束**：只改 pom / 配置 / 加自己的类；**不改基座源码**（如果必须改，写在 README 的「基座改动」节）。

---

## 8. 实施步骤（M1–M4）

### M1（第 1 周）—— 基座跑通 + 工单 CRUD

1. clone `master-jdk17` 到 `E:\github\我的GitHub项目\itsm`（浅克隆或完整克隆均可）
2. 只保留 `yudao-dependencies / yudao-framework / yudao-server / yudao-module-system / yudao-module-infra / yudao-module-bpm`；**取消注释 bpm**
3. 起 MySQL + Redis（Docker 或本地），跑通基座（`yudao-server` 启动，登录、用户管理可用）
4. 新建 `yudao-module-itsm`，建 `itsm_ticket` 等表（Flyway 或 SQL 脚本），写 DO / Mapper / Service / Controller
5. 用基座代码生成器生成基础 CRUD 再改造成工单接口

**验收**：能登录、能创建工单、能列表查看。

### M2（第 2 周）—— 流转 + 通知

1. 画 `itsm_ticket_flow` BPMN（控制台或 API）
2. 创建工单时 `bpmProcessInstanceService.createProcessInstance(...)`
3. 写 `TicketFlowListener` 回写状态
4. 分派 / 处理 / 验收接口（调 `BpmTaskUpdateService`）
5. 通知（站内信；WebSocket 可选）
6. MQ 抽象（local / redis / rabbitmq）

**验收**：一个工单走完「提交 → 分派 → 处理 → 验收 → 关闭」。

### M3（第 3 周）—— SLA + 搜索

1. `itsm_sla_rule` + 配置接口
2. SLA 定时任务（基座 JobHandler）
3. 搜索（db 模式 + es 模式）

**验收**：超时工单被自动标记并通知；能搜到工单。

### M4（第 4 周）—— 报表 + 部署 + 文档

1. 报表接口（统计 SQL + EasyExcel 导出）
2. `docker-compose`（MySQL + Redis + 后端）
3. README：架构图 + 运行 + 技术选型 + **哪些是自研的**
4. （可选）简单压测：列表接口 QPS / 搜索延迟
5. 收尾文档

**验收**：别人 clone 下来能跑起来。

---

## 9. 测试策略

- 单元测试：SLA 计算、状态映射、搜索条件构造、通知路由
- 集成测试：工单 CRUD、Flowable 流转（启动流程 → 推进 → 断言状态）、SLA 扫描（给个过期时间 → 跑一次 → 断言）
- **可开关的两条路径各测一次**
- 不追求覆盖率数字；不写「覆盖率 90%」

---

## 10. 风险

| 风险 | 规避 |
|---|---|
| 芋道代码量大、跑不起来 | 只跑 `yudao-server` + 必要模块；遇到启动失败先看 `yudao-module-system` 的 SQL 是否初始化 |
| 基座版本与文档不符 | 已核对（§3.1） |
| Flowable 学习成本 | 先用基座自带 demo 流程跑通，再画自己的 |
| 4 周做不完 | M1/M2 是核心；M3/M4 可砍（但「可开关」的 db 路径要早做） |
| Docker 没起 / 内存不够 | 15.6G 内存；只起 MySQL + Redis（2 个容器）；ES/RabbitMQ 不常驻 |
| 和已有项目撞 | 不撞：这是「业务 + 工作流」，ModelGate 是「网关」 |

---

## 11. 已定的问题（builder check 后）

| 问题 | 结论 |
|---|---|
| 压测 | M4 做简化版：脚本打列表 + 搜索接口，记录 QPS/P95，README 一个小表（§6.11） |
| 前端 | **不做**（用基座管理端 / curl 验证） |
| 通知渠道 | 基座站内信（`NotifySendService`）；SSE 可选，不自己做 WebSocket（§6.6） |
| 工单状态 vs Flowable | 5 状态 + 加「接单」动作（用户选 B，§6.3） |
| 只做 `/admin-api` | 是（用户选 A；§6.9） |
| SLA 停表口径 | 按「解决」停表，待验收暂停（§6.4） |
| SLA 超时动作 | 只标 `sla_status` + 通知处理人及其部门负责人；**不改派**（§6.4） |
| ES / RabbitMQ 无真实容器 | 接受「代码完整 + mock 单测」；compose 只起 MySQL + Redis（§6.10） |
| 三级数据权限 | 工单表加 `reporter_dept_id` 快照；自定义 `DataPermissionRule`（§6.7） |
