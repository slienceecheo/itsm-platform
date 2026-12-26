# ITSM 工单平台 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在芋道（`master-jdk17`）基座上，新建 `yudao-module-itsm`，交付一个跑得起来的运维工单平台：工单 CRUD → Flowable 流转 → SLA 扫描 → 搜索（db/ES 可开关）→ 通知 → 报表 → docker-compose。

**Architecture:** 保留基座的 `framework / system / infra / bpm`，自研全部落在 `yudao-module-itsm`（`cn.iocoder.yudao.module.itsm`）。Flowable 是唯一状态权威，工单 `status` 是投影，由 `TicketFlowListener`（`FlowableEventListener`，基座自动注册）回写。SLA 用基座 Quartz `JobHandler` 每分钟扫描。搜索与 MQ 各有「兜底实现 / 真组件」两条路径，按开关切换。

**Tech Stack:** Java 17、Spring Boot 3.5.16、MyBatis-Plus、MySQL 8、Redis（Redisson）、Flowable 8.0.0、Quartz（基座 starter）、Easy-Easy（基座 ES starter，可选）、RabbitMQ（可选）、EasyExcel、JUnit 5 + H2（测试）。

**Spec:** `docs/superpowers/specs/2026-12-26-itsm-design.md`

## Global Constraints

- 包名：`cn.iocoder.yudao.module.itsm`（基座 `yudao.info.base-package` 是 `cn.iocoder.yudao.module`，所以新模块必须放这个前缀下，Spring 扫描才认得）
- 基座分支：`master-jdk17`（`2026.11-SNAPSHOT`）——**不改基座源码**；基座提供的一律用基座（`@Idempotent` / `@RateLimiter` / `@Lock4j` / `TenantBaseDO` / `BaseMapperX` / `@DataPermission` / Quartz `JobHandler` / `NotifySendService`）
- 表名前缀 `itsm_`；DO 继承 `TenantBaseDO`（带 `tenant_id` + `creator/create_time/updater/update_time/deleted`）
- 只做 `/admin-api/**`（不做 `/app-api`）
- ES / RabbitMQ 走「可开关」，默认 `db` / `local`；`docker-compose` 只起 MySQL + Redis
- 测试用基座 `BaseDbUnitTest`（H2 + `@Sql(clean.sql)`）
- 每个 Task 结束提交一次；提交信息 `feat(itsm): ...`
- 流程定义 key：`itsm_ticket_flow`；状态枚举：`0 新建 / 1 已分配 / 2 处理中 / 3 待验收 / 4 已关闭`

## Review Focus

1. **Flowable 事件重复/乱序**：`TASK_CREATED` 对同一 `processInstanceId + taskDefineKey` 重复到达时，状态不能被改两次；一条 SQL 条件更新防重
2. **SLA 在待验收期间不算超时**：扫描必须排除 `status IN (3, 4)`，且 `sla_due_time` 在「接单」后才开始计
3. **并发验收**：两个人同时点验收，只有一个人能改状态成功（CAS `WHERE status = ?`）
4. **搜索开关关闭时**：`TicketSearchService` 必须走 `db` 实现，且不依赖 ES 容器
5. **缓存与 DB 的一致性**：状态变更后详情缓存必须失效（写时删 key），否则读到旧状态

---

## File Structure（`yudao-module-itsm`）

```
yudao-module-itsm/
├── pom.xml
└── src/main/java/cn/iocoder/yudao/module/itsm/
    ├── controller/admin/ticket/        TicketController（+ vo/）
    ├── controller/admin/category/      TicketCategoryController（+ vo/）
    ├── controller/admin/sla/           SlaRuleController（+ vo/）
    ├── convert/                        TicketConvert（MapStruct）
    ├── dal/dataobject/                 TicketDO / TicketCategoryDO / SlaRuleDO / TicketCommentDO / TicketAttachmentDO / TicketFlowLogDO
    ├── dal/mysql/                      TicketMapper / TicketCategoryMapper / SlaRuleMapper / …
    ├── dal/es/                         TicketEsDO / TicketEsMapper（可选）
    ├── enums/                          TicketStatusEnum / TicketPriorityEnum / SlaStatusEnum
    ├── framework/web/                  （如需）
    ├── job/                            SlaScanJob（JobHandler）
    ├── mq/                             TicketEventPublisher / listeners
    ├── service/ticket/                 TicketService / TicketServiceImpl
    ├── service/sla/                    SlaService / SlaServiceImpl
    ├── service/search/                 TicketSearchService + impl（db/es）
    ├── service/notify/                 TicketNotifyService
    └── service/report/                 TicketReportService
└── src/main/resources/
    ├── sql/itsm_tables.sql             （H2 测试用 create_tables）
    └── mapper/…                        （XML，如有）
```

---

## Task 1: 建模块骨架 + 启用 bpm + 工单表

**Files:**
- Create: `yudao-module-itsm/pom.xml`、`src/main/java/.../enums/TicketStatusEnum.java`、`.../dal/dataobject/TicketDO.java`、`.../dal/mysql/TicketMapper.java`
- Modify: `pom.xml`（加 module + 取消注释 `yudao-module-bpm`）、`yudao-server/pom.xml`（加 itsm + bpm 依赖）
- Create: `yudao-module-itsm/src/test/resources/sql/create_tables.sql`（H2 的 itsm 表）
- Test: `yudao-module-itsm/src/test/java/.../dal/TicketMapperTest.java`

**Interfaces:**
- Produces: `TicketDO`（`id, ticketNo, title, content, categoryId, priority, status, reporterId, reporterDeptId, assigneeId, processInstanceId, slaDueTime, slaStatus, acceptedTime, resolvedTime, closedTime`）+ `TicketMapper extends BaseMapperX<TicketDO>`
- Produces: `TicketStatusEnum`：`NEW(0) ASSIGNED(1) PROCESSING(2) PENDING_ACCEPT(3) CLOSED(4)`

- [ ] **Step 1: 写失败的测试** — `TicketMapperTest extends BaseDbUnitTest`：插入一条 `TicketDO`，按 `ticketNo` 查回来（`selectByTicketNo`），断言字段相等
- [ ] **Step 2: 跑测试确认失败**（`mvn -pl yudao-module-itsm test -Dtest=TicketMapperTest` → compile error：类不存在）
- [ ] **Step 3: 建 `yudao-module-itsm` 模块 + pom + 表 + DO + Mapper**

  H2 测试表（`create_tables.sql`）按 `itsm_ticket` 全量字段建；DO 继承 `TenantBaseDO`；Mapper 用 `@Mapper` + `BaseMapperX`；`selectByTicketNo` 用 `selectOne(TicketDO::getTicketNo, ticketNo)`
- [ ] **Step 4: 跑测试确认通过**
- [ ] **Step 5: `mvn -pl yudao-module-itsm test` + 提交**

```bash
git add yudao-module-itsm pom.xml yudao-server/pom.xml
git commit -m "feat(itsm): module skeleton, ticket table and mapper"
```

---

## Task 2: 工单 CRUD 接口（管理端）

**Files:**
- Create: `controller/admin/ticket/TicketController.java` + `vo/TicketCreateReqVO.java` / `TicketPageReqVO.java` / `TicketRespVO.java`
- Create: `service/ticket/TicketService.java` + `TicketServiceImpl.java`
- Create: `convert/TicketConvert.java`
- Test: `.../service/TicketServiceTest.java`、`.../controller/TicketControllerTest.java`

**Interfaces:**
- Consumes: Task 1 的 `TicketDO` / `TicketMapper`
- Produces: `Long TicketService.createTicket(TicketCreateReqVO)`、`PageResult<TicketDO> getTicketPage(TicketPageReqVO)`、`TicketDO getTicket(Long id)`、`void updateTicketStatus(Long id, TicketStatusEnum from, TicketStatusEnum to)`（CAS 版）
- Produces: 接口路径 `/itsm/ticket/page`（GET）、`/itsm/ticket/create`（POST）、`/itsm/ticket/get`（GET）、`/itsm/ticket/update-status`（POST）

- [ ] **Step 1: 写失败的测试** — `TicketServiceTest`：`createTicket` 生成 `ticketNo`（`T{yyyyMMdd}{序号}`）、状态为 `NEW`、`reporterDeptId` 取当前用户部门
- [ ] **Step 2: 确认失败**
- [ ] **Step 3: 实现 `TicketServiceImpl`**（`createTicket` 用 `@Idempotent` 标在 Controller 上防重复提交 —— 基座注解，不自己写）
- [ ] **Step 4: 实现 `TicketController`**（`@PreAuthorize("@ss.hasPermission('itsm:ticket:query')")` 等，参考 `UserController` 的写法）
- [ ] **Step 5: 跑测试通过 + 提交**

---

## Task 3: Flowable 流程定义（BPMN）+ 启动流程实例

**Files:**
- Create: `src/main/resources/bpmn/itsm_ticket_flow.bpmn20.xml`
- Create: `service/ticket/TicketFlowService.java`（`startFlow(TicketDO ticket)`）
- Modify: `TicketServiceImpl.createTicket` → 启动流程实例，回写 `processInstanceId`
- Test: `.../service/TicketFlowTest.java`（`BaseFlowableUnitTest` 或 `BaseDbUnitTest` + Flowable 引擎）

**Interfaces:**
- Consumes: 基座 `BpmProcessInstanceApi.createProcessInstance(Long userId, BpmProcessInstanceCreateReqDTO)`（`processDefinitionKey = "itsm_ticket_flow"`，`businessKey = ticket.getId().toString()`，`variables = {ticketId, priority, categoryId, tenantId}`）
- Produces: `TicketDO.processInstanceId` 被写入

- [ ] **Step 1: 写 BPMN**（6 个节点：start → 分派 → 处理 → 验收 → gateway → end；**接单不是流程节点**，是工单自己的动作）
- [ ] **Step 2: 部署流程**（`BpmModelService.createModel` 或直接把 BPMN 放 `resources/bpmn/` 让 Flowable 自动部署 —— 先试自动部署，不行再走 API）
- [ ] **Step 3: 测试**：`createTicket` 后断言 `processInstanceId` 非空，且 Flowable 里能查到该实例
- [ ] **Step 4: 跑测试通过 + 提交**

---

## Task 4: 状态投影监听器（`TicketFlowListener`）+ 接单动作

**Files:**
- Create: `framework/flowable/TicketFlowListener.java`（`@Component implements FlowableEventListener` —— 基座 `BpmFlowableConfiguration` 用 `ObjectProvider<FlowableEventListener>` 自动注册，**不改基座配置**）
- Create: `service/ticket/TicketAcceptService.java`（接单）
- Modify: `TicketServiceImpl`：`acceptTicket(Long id, Long userId)` —— 写 `acceptedTime`，状态 `1→2`
- Test: `.../TicketFlowListenerTest.java`

**Interfaces:**
- Consumes: `TicketMapper`
- Produces: `void TicketFlowListener.onEvent(FlowableEvent)`（按 `event.getType()` 分支）
- Produces: `void TicketService.acceptTicket(Long ticketId, Long userId)`

**映射表**（spec §6.3）：

| 事件 / 动作 | 状态 |
|---|---|
| 创建工单 | 0 NEW |
| `TASK_CREATED`（分派节点 taskDefineKey=`assign`） | 1 ASSIGNED |
| 接单（`acceptTicket`） | 2 PROCESSING |
| `TASK_CREATED`（验收节点 `accept`） | 3 PENDING_ACCEPT |
| 网关通过 → 流程结束 | 4 CLOSED |

- [ ] **Step 1: 写失败的测试** —— 起流程 → 推进到分派节点 → 断言 `status = ASSIGNED`；调 `acceptTicket` → `status = PROCESSING`
- [ ] **Step 2: 实现 `TicketFlowListener`**（`event.getType()` 用 `FlowableEngineEventType.TASK_CREATED` 等；从 `event.getProcessInstanceId()` 查工单；`taskDefineKey` 从 event 的 `FlowElement` 取）
- [ ] **Step 3: 幂等** —— `UPDATE itsm_ticket SET status=? WHERE id=? AND status<>?`（条件更新，天然幂等）
- [ ] **Step 4: 跑测试 + 提交**

---

## Task 5: 分派 / 处理 / 验收接口（调基座 `BpmTaskUpdateService`）

**Files:**
- Create: `controller/admin/ticket/TicketTaskController.java`（`/itsm/ticket/assign`、`/complete`、`/accept`）
- Modify: `TicketService` 加 `assignTicket`、`completeTicket`、`acceptTicket`
- Test: 集成测试走完一条工单

**Interfaces:**
- Consumes: 基座 `BpmTaskUpdateService.approveTask(Long userId, BpmTaskApproveReqVO)` / `rejectTask`
- Produces: 一套能跑完「提交 → 分派 → 接单 → 处理完成 → 验收通过 → 关闭」的接口

- [ ] **Step 1: 写集成测试** —— 从 create 到 closed 走完整条链，断言每步状态
- [ ] **Step 2: 实现接口**（调 `bpmTaskUpdateService.approveTask` 推进 Flowable）
- [ ] **Step 3: 跑测试 + 提交**

---

## Task 6: SLA 规则表 + SLA 扫描（Quartz `JobHandler`）

**Files:**
- Create: `dal/dataobject/SlaRuleDO.java`、`dal/mysql/SlaRuleMapper.java`、`service/sla/SlaService.java`、`job/SlaScanJob.java`（`@Component implements JobHandler`）
- Create: `controller/admin/sla/SlaRuleController.java`
- Test: `.../service/SlaServiceTest.java`

**Interfaces:**
- Consumes: `TicketMapper`、`SlaRuleMapper`、基座 `AdminUserApi`（取部门负责人）
- Produces: `String JobHandler.execute(String param)`（bean 名 = `slaScanJob`）
- Produces: `int SlaService.scanOnce(LocalDateTime now)`（返回处理条数，便于测试）

**SLA 口径**（spec §6.4）：按「解决」停表（`resolvedTime`）；待验收期间**暂停**——扫描**排除 `status IN (3,4)`**；
超时 → `slaStatus = 2` + 通知处理人 + 部门负责人（`AdminUserApi.getUser` 找 `dept.leaderUserId`），**不改派**；
防重：`@Lock4j` + Redis 标记 `itsm:sla:notified:{ticketId}:{level}`

- [ ] **Step 1: 写失败的测试** —— 造 3 条工单：正常 / 即将超时 / 已超时（`slaDueTime` 分别是 future / near / past），调 `scanOnce(now)`，断言各自的 `slaStatus`
- [ ] **Step 2: 实现 `SlaService.scanOnce`**（`slaDueTime < now` 且 `status NOT IN (3,4)` → 超时；`slaDueTime` 在 `[now, now+warn]` → 即将超时；`LIMIT` 分批）
- [ ] **Step 3: 实现 `SlaScanJob implements JobHandler`**（`return "ok"`）
- [ ] **Step 4: 跑测试 + 提交**

---

## Task 7: 搜索（可开关：db / es）

**Files:**
- Create: `service/search/TicketSearchService.java`（接口）+ `TicketSearchServiceDbImpl` + `TicketSearchServiceEsImpl`
- Create: `dal/es/TicketEsDO.java`、`dal/es/TicketEsMapper.java`（可选）
- Create: `controller/admin/ticket/TicketSearchController.java`（`/itsm/ticket/search`）
- Test: `.../TicketSearchServiceTest.java`

**Interfaces:**
- 接口：`PageResult<TicketDO> search(TicketSearchReqVO req)`（`keyword`、`status`、`priority`、`createTime` 范围）
- `gateway.itsm.search.mode`（`db` 默认 / `elasticsearch`）→ `@ConditionalOnProperty` 选实现
- `db` 实现：`LambdaQueryWrapperX` + `like(TicketDO::getTitle, kw).or().like(TicketDO::getContent, kw)`
- `es` 实现：Easy-ES `TicketEsMapper`（`@EsMapperScan`）——**没有真实 ES，只保证单测**

- [ ] **Step 1: 写失败的测试** —— `db` 实现：插两条工单，按 keyword 搜到 1 条
- [ ] **Step 2: 实现 `TicketSearchServiceDbImpl`**
- [ ] **Step 3: 实现 `TicketSearchServiceEsImpl`**（`@ConditionalOnProperty(name="gateway.itsm.search.mode", havingValue="elasticsearch")`）
- [ ] **Step 4: 跑测试 + 提交**

---

## Task 8: 通知（基座站内信）+ MQ 抽象（local / redis / rabbitmq）

**Files:**
- Create: `service/notify/TicketNotifyService.java` + impl
- Create: `mq/TicketEventPublisher.java`（`@ConditionalOnProperty`：local / redis / rabbitmq 三个实现）
- Create: `mq/TicketEventListener.java`（`@EventListener` / MQ 消费者）
- Test: `.../TicketNotifyServiceTest.java`

**Interfaces:**
- Consumes: 基座 `NotifySendService.sendSingleNotify(userId, userType, templateCode, params)`、`NotifyTemplate`
- Produces: `void TicketNotifyService.notifyTicketAssigned(TicketDO ticket)`

- [ ] **Step 1: 写失败的测试**（mock `NotifySendService`，断言被调用一次）
- [ ] **Step 2: 实现 `TicketNotifyService`**（四个模板：`itsm_ticket_assigned` / `itsm_ticket_rejected` / `itsm_sla_warning` / `itsm_sla_overdue`）
- [ ] **Step 3: 实现 MQ 抽象**（`gateway.itsm.mq.mode` 默认 `local` = `ApplicationEventPublisher`）
- [ ] **Step 4: 跑测试 + 提交**

---

## Task 9: 工单详情缓存（击穿保护）+ 列表深分页 + CAS 并发控制

**Files:**
- Create: `service/ticket/TicketCacheService.java`
- Modify: `TicketMapper` 加延迟关联 SQL（XML 或 `@Select`）
- Test: `.../TicketCacheTest.java`、`.../TicketPageTest.java`

**Interfaces:**
- `TicketDO TicketCacheService.get(Long id)`（Redis key `itsm:ticket:{id}`，TTL 5min）
- `void TicketCacheService.evict(Long id)`（写时删 key）
- `@Lock4j` 击穿保护（double-check）

- [ ] **Step 1: 写失败的测试** —— 缓存 miss → 回填；`evict` 后下一次读能拿到新值
- [ ] **Step 2: 实现 `TicketCacheService`**
- [ ] **Step 3: 实现延迟关联 SQL**（`JOIN (SELECT id ... LIMIT ?, ?)`）+ 复合索引 `idx_status_priority`
- [ ] **Step 4: 跑测试 + 提交**

---

## Task 10: 报表 + Excel 导出

**Files:**
- Create: `service/report/TicketReportService.java`、`controller/admin/ticket/TicketReportController.java`
- Test: `.../TicketReportServiceTest.java`

**Interfaces:**
- `List<TicketCountRespVO> countByStatus()`、`List<TicketCountRespVO> countByCategory()`、`double slaAchieveRate()`
- 导出：基座 `ExcelUtils.write`（EasyExcel）

- [ ] **Step 1: 写测试**（造几单，断言统计数字）
- [ ] **Step 2: 实现报表 Service + Controller**（`/itsm/ticket/report/*`）
- [ ] **Step 3: 导出接口**（`EasyExcel` 写 `HttpServletResponse`，参考 `UserController.exportUser`）
- [ ] **Step 4: 跑测试 + 提交**

---

## Task 11: 数据权限（三级可见范围）

**Files:**
- Create: `framework/datapermission/ItsmTicketDataPermissionRule.java`（`implements DataPermissionRule`）
- Modify: `TicketMapper` 的查询加 `@DataPermission`
- Test: `.../ItsmTicketDataPermissionRuleTest.java`

**Interfaces:**
- 「我的」= `reporterId = me OR assigneeId = me`；「我部门」= `reporterDeptId IN (myDeptTree)`；「全部」= 无限制
- 基座 `DeptDataPermissionRule` 单列不够 → 自定义规则

- [ ] **Step 1: 写失败的测试**（mock 用户 + 部门树，断言 SQL 里出现对应条件）
- [ ] **Step 2: 实现 `ItsmTicketDataPermissionRule`**
- [ ] **Step 3: 跑测试 + 提交**

---

## Task 12: docker-compose + README + 收尾

**Files:**
- Create: `docker-compose.yml`（MySQL + Redis + 后端）
- Create: `README.md`（架构图、怎么跑、技术选型、**哪些是自研的**）
- Create: `docs/itsm-api.md`（接口清单）

- [ ] **Step 1: `docker-compose.yml`** — MySQL 8 + Redis 7 + `yudao-server` 镜像（或本地 jar 启动）
- [ ] **Step 2: README** — 架构图 / 运行 / 自研边界表 / 已知不足
- [ ] **Step 3: 全量测试 + 提交**

---

## Self-Review（写完之后的检查）

- **Spec 覆盖**：§4 里程碑 M1–M4 对应 Task 1–12；§6.1–6.11 每个决策都落到 Task（6.3 状态投影→T4；6.4 SLA→T6；6.5 搜索→T7；6.6 通知→T8；6.7 权限→T11；6.8 缓存→T9；6.9 admin-api→全程；6.10 可开关→T7/T8）
- **类型一致性**：`TicketDO` 字段在 Task 1 定义，后续 Task 引用同一名字（`acceptedTime` 不是 `acceptTime`）
- **Review Focus** 5 条都各有测试：T4（重复事件）、T6（待验收排除）、T9（CAS）、T7（db 模式）、T9（缓存失效）
- **比例**：12 个 Task，每个 3–5 步，比 spec 略长但可接受

---

## 执行方式

- **Subagent-driven**（推荐）：每个 Task 由干净上下文的 subagent 实现 + 一个 reviewer 检查，最后整分支审查。Task 之间接口依赖多（`TicketDO` / `TicketService`），reviewer 能抓住跨 Task 的不一致。
- **Native**：我在本会话逐个 Task 做，最后请一个干净上下文 reviewer 审整个分支。最快，但只有最后一道审查。
