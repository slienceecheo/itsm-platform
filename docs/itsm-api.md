# ITSM 工单平台 · 接口清单（`/admin-api`）

> 所有接口都在管理端前缀 `/admin-api` 下（设计文档 §6.9：只做管理端，不做 `controller/app/`）。
> 服务默认端口 `48080`，本地直连示例：`http://127.0.0.1:48080/admin-api/...`。
>
> - 统一响应：`CommonResult<T>` = `{ "code": 0, "data": ..., "msg": "" }`；`code != 0` 为业务错误（错误码见 `yudao-module-itsm` 的 `ErrorCodeConstants`，段 `1-070-000-000` / `1-070-001-000`）。
> - **HTTP 状态永远是 200**：基座 `GlobalExceptionHandler`（`@RestControllerAdvice`）把 `ServiceException` / `AccessDeniedException` 都翻译成 `CommonResult` JSON，不设置 HTTP 状态码；安全过滤器里的 `AccessDeniedHandlerImpl` / `AuthenticationEntryPointImpl` 也只 `writeJSON` 响应体。**判断成功与否只看 `code`，不要看 HTTP 状态**。
> - 两类「没权限 / 不能操作」的响应（都写在 `code` 里）：
>   - 缺 `@PreAuthorize` 权限字符串（`@ss.hasPermission(...)` 返回 false → 抛 `AccessDeniedException`）→ `{ "code": 403, "msg": "没有该操作权限" }`（`GlobalErrorCodeConstants.FORBIDDEN`）；
>   - Flowable 任务审批人校验失败（`validateTask` 抛 `ServiceException`）→ `{ "code": 1009005001, "msg": "操作失败，原因：该任务的审批人不是你" }`（`TASK_OPERATE_FAIL_ASSIGN_NOT_SELF`，文档里写作 `1_009_005_001`）。
> - 未登录 / token 无效：`{ "code": 401, "msg": "账号未登录" }`（走 `AuthenticationEntryPointImpl` 或过滤器，HTTP 仍是 200）。
> - 鉴权：请求头 `Authorization: Bearer <accessToken>` + `tenant-id: 1`（基座登录接口签发；见文末「本地调试怎么拿 token」）。
> - 权限：每个接口标注的 `@PreAuthorize("@ss.hasPermission('...')")`；7 个权限字符串由 `sql/mysql/itsm.sql` 的菜单种子数据提供，租户 1 的 `super_admin`（role_id=1）已授权。
> - 分页：`PageParam` 的查询参数 `pageNo`（默认 1，≥1）、`pageSize`（默认 10，1~200）；返回 `PageResult<T>` = `{ "list": [...], "total": n }`。
> - 时间格式：请求参数 `yyyy-MM-dd HH:mm:ss`；响应体里的 `LocalDateTime` 按基座 Jackson 配置序列化为毫秒时间戳（`write-dates-as-timestamps: true`）。

## 枚举速查

| 枚举 | 取值 |
|---|---|
| 工单状态 `TicketStatusEnum`（`status`） | `0` 新建 / `1` 已分配 / `2` 处理中 / `3` 待验收 / `4` 已关闭 |
| 优先级 `TicketPriorityEnum`（`priority`） | `1` 低 / `2` 中 / `3` 高 / `4` 紧急（数值越大越紧急） |
| SLA 状态 `SlaStatusEnum`（`slaStatus`） | `0` 正常 / `1` 即将超时 / `2` 已超时 |

## 状态机（设计文档 §6.1 / §6.3）

工单 `status` 是 **Flowable 流程状态的投影**，不是独立状态机：Service 不写 if-else 状态流转，由 `TicketFlowListener` 监听 Flowable 事件回写。

```
                       createTicket
                            │  (启动流程实例 → TASK_CREATED(assign))
                            ▼
        ┌──────────────► 1 已分配 ──── POST /assign ────► 1 已分配 (写 assignee_id，TASK_CREATED(handle))
        │                    │
        │                    │ POST /accept  ← 「接单」：工单自己的动作，不推进 Flowable，写 accepted_time
        │                    ▼
        │              2 处理中 ◄──────────────────────────┐
        │                    │                             │
        │                    │ POST /complete               │ POST /reject-acceptance
        │                    │ (TASK_CREATED(accept)，写 resolved_time) │ (退回 handle，清 resolved_time)
        │                    ▼                             │
        │              3 待验收 ────────────────────────────┘
        │                    │
        │                    │ POST /acceptance (流程结束 → APPROVE，写 closed_time)
        │                    ▼
        │              4 已关闭（终态）
        │
        └── POST /reject-assignment：退回 assign 节点（2 处理中 → 1 已分配，清空 assignee_id 与 accepted_time）
```

| 动作 | 接口 | 前置状态 | 结果状态 | 写的字段 |
|---|---|---|---|---|
| 创建 | `POST /itsm/ticket/create` | — | `0 新建` →（`TASK_CREATED(assign)` 同步触发）→ `1 已分配` | `ticket_no`、`reporter_id`、`reporter_dept_id`、`sla_due_time`、`process_instance_id` |
| 分派 | `POST /itsm/ticket/assign` | `1 已分配`（存在 `assign` 待办） | `1 已分配`（处理节点任务创建） | `assignee_id`，清 `accepted_time` |
| **接单** | `POST /itsm/ticket/accept` | `1 已分配` | `2 处理中` | `accepted_time` |
| 处理完成 | `POST /itsm/ticket/complete` | `2 处理中`（存在 `handle` 待办） | `3 待验收` | `resolved_time` |
| **验收通过** | `POST /itsm/ticket/acceptance` | `3 待验收`（存在 `accept` 待办） | `4 已关闭` | `closed_time` |
| 验收驳回 | `POST /itsm/ticket/reject-acceptance` | `3 待验收` | `2 处理中` | 清 `resolved_time` |
| 处理人退回 | `POST /itsm/ticket/reject-assignment` | `2 处理中` | `1 已分配` | 清 `assignee_id`、`accepted_time` |
| 状态 CAS 更新 | `POST /itsm/ticket/update-status` | `from` | `to` | 仅 `status`（**不推进 Flowable**，供管理/补偿用，不走流程） |

> ⚠️ **命名不要混**：`/accept` 是**接单**（1 → 2，写 `accepted_time`）；`/acceptance` 是**验收通过**（3 → 4，关闭工单）。
> 两个动作不一样，接口名刻意区分开（`TicketTaskController` 类注释）。

**流程定义**：`bpmn/itsm_ticket_flow.bpmn20.xml`，流程 key `itsm_ticket_flow`。
节点：`start → assign（发起人部门负责人，candidateStrategy=37）→ handle（审批人自选，34）→ accept（发起人自己，36）→ acceptGateway → end`；
网关驳回条件 `PROCESS_OUTCOME == 'REJECTED'` 回 `handle`，默认连线验收通过。
应用启动时 `TicketFlowDefinitionInitializer` 会按租户幂等部署这个流程定义（`bpm_process_definition_info` 里没有活跃 `itsm_ticket_flow` 时部署，不依赖 SQL）。

**谁可以操作**：6 个流转接口统一挂 `itsm:ticket:update` 权限；权限校验通过后，真正的角色限制在 Flowable 任务审批人校验（基座 `BpmTaskQueryService#validateTask`：`assign` 节点的任务 `assignee` 不是当前用户，就抛 `ServiceException(TASK_OPERATE_FAIL_ASSIGN_NOT_SELF)` → 响应 `code = 1_009_005_001`，`msg = "操作失败，原因：该任务的审批人不是你"`。**注意这不是 HTTP 403**，基座把 `ServiceException` 翻译成 HTTP 200 + `CommonResult`，见开头「HTTP 状态永远是 200」）。工单表的 `assignee_id` 与 Flowable 任务处理人同步（分派时写入）。

---

## 1. 工单 · `TicketController`（`/admin-api/itsm/ticket`）

### 1.1 创建工单

- `POST /admin-api/itsm/ticket/create`
- 权限：`itsm:ticket:create`
- 幂等：基座 `@Idempotent(timeout = 5s, keyResolver = UserIdempotentKeyResolver)`——同一用户 5 秒内提交完全相同的请求会返回「工单正在提交中，请勿重复操作」
- 请求体 `TicketCreateReqVO`：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `title` | string | 是 | 标题，≤255 字符 |
| `content` | string | 否 | 描述 |
| `categoryId` | long | 否 | 分类编号（用于匹配 SLA 规则；分类表 `itsm_ticket_category` 目前无维护接口） |
| `priority` | int | 是 | 优先级 `1..4`（`TicketPriorityEnum`） |
| `assigneeId` | long | 否 | **已废弃：创建时被忽略，不会落库**（VO 中保留仅为向后兼容）。处理人只能通过 `POST /itsm/ticket/assign` 分派（分派同时推进 Flowable 的 `handle` 任务并写 `assignee_id`）。不能在创建时写入的原因：`handle` 节点是「审批人自选」(`candidateStrategy=34`)，只有 `assign` 时 `nextAssignees` 才会把任务分给处理人；若创建时把 `assigneeId` 落库，会出现「状态 1 已分配 + 工单表有处理人，但 `handle` 任务无处理人」的半坏状态（接单能过、处理完不成） |

- 响应：`CommonResult<Long>`（新工单编号）
- 副作用：生成 `ticketNo = T{yyyyMMdd}{4 位当日序号}`；写入 `reporterId = 当前登录用户`、`reporterDeptId = 当前登录用户部门`（快照）；按 `(categoryId, priority)` 匹配 `itsm_sla_rule` 算 `slaDueTime = now + durationMinutes`（无规则则为 `null`）；启动 Flowable 流程实例并回写 `processInstanceId`；事务提交后发 `ticket_created` 事件（db 模式无消费者、静默短路）。
- 并发注意：`ticketNo` 取「当日最大号 + 1」；并发创建撞 `uk_ticket_no` 唯一索引时，服务端会重新取号并重试插入（最多 3 次，含首次），仍冲突才抛错回滚（不会重号，也不会因一次冲突直接丢单）。`createTicket` 的事务隔离级别是 `READ_COMMITTED`（MySQL 默认 `REPEATABLE_READ` 下重试看不到并发事务刚提交的号，重试会空转）。

### 1.2 工单分页

- `GET /admin-api/itsm/ticket/page`
- 权限：`itsm:ticket:query`
- 查询参数 `TicketPageReqVO`（继承 `PageParam`）：

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `pageNo` | int | 否 | 默认 1 |
| `pageSize` | int | 否 | 默认 10，最大 200 |
| `status` | int | 否 | `0..4` |
| `priority` | int | 否 | `1..4` |
| `keyword` | string | 否 | 模糊匹配 `title LIKE %kw% OR content LIKE %kw%` |
| `createTime` | datetime[] | 否 | 创建时间范围 `[start, end]`，格式 `yyyy-MM-dd HH:mm:ss` |

- 响应：`CommonResult<PageResult<TicketRespVO>>`
- 行为：按 `id DESC` 排序；**数据权限**（设计文档 §6.7）按当前用户的可见范围过滤（`all` 看全部 / `self` 看 `reporterId = 我 OR assigneeId = 我` / 部门看 `reporterDeptId IN 部门树`，多角色取并集）；**深分页**：`offset = (pageNo-1)*pageSize > 1000` 且没有 `keyword` 与 `createTime` 时走延迟关联 SQL（`JOIN (SELECT id ... LIMIT offset, size)`），只支持 `status` / `priority` 过滤，其他情况走普通分页。

### 1.3 工单详情

- `GET /admin-api/itsm/ticket/get?id={id}`
- 权限：`itsm:ticket:query`
- 查询参数：`id`（必填，工单编号）
- 响应：`CommonResult<TicketRespVO>`；工单不存在、或**不在当前用户数据权限可见范围内**（缓存命中路径由 Java 侧 `ItsmTicketDataPermissionRule#isVisible` 校验）都返回 `data: null`（不泄露工单是否存在）
- 缓存：详情走 `TicketCacheService`，key `itsm:ticket:{tenantId}:{id}`（TTL 5 分钟；不存在缓存的空值标记 `__NULL__` TTL 30 秒；miss 时 `@Lock4j` 锁 `itsm:ticket:lock:{id}` 二次检查回源，击穿保护）。**注意：缓存 key 带 `tenantId`，偏离设计文档 §6.8.1 的 `itsm:ticket:{id}`**（多租户隔离，见 README「关键设计决策」）。

### 1.4 更新工单状态（CAS）

- `POST /admin-api/itsm/ticket/update-status`
- 权限：`itsm:ticket:update`
- 请求体 `TicketUpdateStatusReqVO`：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | long | 是 | 工单编号 |
| `from` | int | 是 | 期望的当前状态（CAS 比较值，`0..4`） |
| `to` | int | 是 | 新状态（`0..4`，不能与 `from` 相同） |

- 响应：`CommonResult<Boolean>`（成功 `true`）
- 行为：`UPDATE itsm_ticket SET status = to, updater/update_time WHERE id = ? AND status = from`；影响 0 行时区分「工单不存在」`1_070_000_000` 与「状态已变更」`1_070_000_001`；成功后删详情缓存并发 `ticket_updated` 事件。
- 注意：这是**并发控制**（防两个人同时改乱状态），不是幂等；且它**只改工单表，不推进 Flowable 流程**，正常业务请走 6 个流转接口。

---

## 2. 工单流转 · `TicketTaskController`（`/admin-api/itsm/ticket`）

6 个接口全部 `POST`、权限统一 `itsm:ticket:update`、返回 `CommonResult<Boolean>`（成功 `true`）。都会调用基座 `BpmTaskUpdateService`（`approveTask` / `rejectTask`）推进 Flowable，状态由监听器投影回写；成功后删详情缓存并按事件类型发事件（`ticket_assigned` / `ticket_rejected` / `ticket_updated`）。

| # | 路径 | 请求体 | 说明 | 错误码 |
|---|---|---|---|---|
| 2.1 | `POST /admin-api/itsm/ticket/assign` | `TicketAssignReqVO`: `{ "id": long, "assigneeId": long }` | 分派：当前用户必须是 `assign` 待办的处理人（发起人部门负责人）；校验 `assigneeId` 存在且启用；写 `assignee_id`、清 `accepted_time`；发 `ticket_assigned` 通知处理人 | `1_070_000_000` 工单不存在、`1_070_000_004` 未启动流程、`1_070_000_005` 当前没有「分派」任务、`1_070_000_007` 处理人无效、`1_009_005_001`（`TASK_OPERATE_FAIL_ASSIGN_NOT_SELF`，不是分派任务的处理人）、`403`（缺 `itsm:ticket:update` 权限） |
| 2.2 | `POST /admin-api/itsm/ticket/accept` | `TicketTaskReqVO`: `{ "id": long }` | **接单**：1 已分配 → 2 处理中，写 `accepted_time`；**不推进 Flowable**；`assignee_id` 非空时只有被分派人可接单；CAS 条件更新 | `1_070_000_000`、`1_070_000_006` 只有被分派的处理人可以接单、`1_070_000_001` 状态已变更 |
| 2.3 | `POST /admin-api/itsm/ticket/complete` | `TicketTaskReqVO`: `{ "id": long }` | 处理完成：当前用户必须是 `handle` 待办的处理人；审批通过 `handle` 任务 → `accept` 任务创建 → 监听器投影 `3 待验收`；随后写 `resolved_time`（SLA 停表） | `1_070_000_000`、`1_070_000_004`、`1_070_000_005` 当前没有「处理」任务、`1_009_005_001`（`TASK_OPERATE_FAIL_ASSIGN_NOT_SELF`，不是处理任务的处理人）、`403`（缺权限） |
| 2.4 | `POST /admin-api/itsm/ticket/acceptance` | `TicketTaskReqVO`: `{ "id": long }` | **验收通过**：当前用户必须是 `accept` 待办的处理人（提交人自己）；显式写流程变量 `PROCESS_OUTCOME = APPROVED` → 流程结束 → 监听器置 `4 已关闭` 并写 `closed_time` | `1_070_000_000`、`1_070_000_004`、`1_070_000_005` 当前没有「验收」任务、基座任务审批人校验 |
| 2.5 | `POST /admin-api/itsm/ticket/reject-acceptance` | `TicketRejectReqVO`: `{ "id": long, "reason": string }`（`reason` 必填，≤512） | 验收驳回：提交人验收不通过 → 退回 `handle` 节点 → 监听器投影 `2 处理中`；清 `resolved_time`（SLA 恢复计时）；发 `ticket_rejected` 通知处理人 | 同上 + 参数校验 `reason` 不能为空 |
| 2.6 | `POST /admin-api/itsm/ticket/reject-assignment` | `TicketRejectReqVO`: `{ "id": long, "reason": string }` | 处理人退回分派节点：当前用户必须是 `handle` 待办处理人 → 退回 `assign` 节点 → 监听器投影 `1 已分配`；清 `assignee_id` 与 `accepted_time`；发 `ticket_rejected` 通知提交人（`assignee_id` 已清空） | 同上 |

**分派说明**：`assign` 节点的候选人策略是 `37 发起人部门负责人`（取发起人所在部门第 1 级负责人）；找不到部门负责人时按 `assignEmptyHandlerType=4` 走基座「审批人为空」策略。`handle` 节点是 `34 审批人自选`，所以分派时必须带 `nextAssignees={handle:[assigneeId]}`；重新分派时 `TicketServiceImpl#overrideHandleAssignees` 会先覆盖流程变量里的旧处理人（否则基座不允许覆盖，重新分派会仍分给旧处理人）。

---

## 3. 工单搜索 · `TicketSearchController`（`/admin-api/itsm/ticket`）

### 3.1 搜索工单

- `GET /admin-api/itsm/ticket/search`
- 权限：`itsm:ticket:query`
- 查询参数：与 `/page` 完全相同的 `TicketSearchReqVO`（`pageNo`、`pageSize`、`status`、`priority`、`keyword`、`createTime[]`）
- 响应：`CommonResult<PageResult<TicketRespVO>>`
- 实现由 `gateway.itsm.search.mode` 决定（设计文档 §4.2 / §6.5）：
  - `db`（默认）：MyBatis-Plus 条件构造 `(title LIKE %kw% OR content LIKE %kw%)` 嵌套在 `AND` 中，加 `status` / `priority` / `createTime` 过滤，`id DESC`；走基座租户拦截器 + 数据权限规则（`@DataPermission`）
  - `elasticsearch`：`TicketSearchServiceEsImpl` → Easy-ES `TicketEsMapper.pageQuery`（索引 `itsm_ticket`；`title`/`content` IK 分词、`status`/`priority`/`tenantId` keyword/long 过滤、`createTime` 范围；租户与数据权限在 `TicketEsQueryBuilder` 里显式拼进 DSL；单页上限 200）
- 启动校验：`gateway.itsm.search.mode` 非法值（含大小写不匹配；以及「配置项存在但值为空白」如 `mode: ""`——`@ConditionalOnProperty` 不会把它当作未配置）启动失败；`elasticsearch` 模式启动时 `ping()` 失败 → 启动失败并提示 `gateway.itsm.search.mode=elasticsearch，但 Elasticsearch 不可达`，**不静默降级到 db**。

---

## 4. 工单报表 · `TicketReportController`（`/admin-api/itsm/ticket/report`）

报表是**租户级全量统计**（`TicketReportServiceImpl` 标了 `@DataPermission(enable = false)`，不按工单三级可见范围过滤，由 `itsm:report:query` 权限单独控制是否可看）。

### 4.1 报表汇总

- `GET /admin-api/itsm/ticket/report/summary`
- 权限：`itsm:report:query`
- 请求参数：无
- 响应：`CommonResult<TicketReportSummaryRespVO>`：

| 字段 | 类型 | 口径 |
|---|---|---|
| `totalCount` | long | 当前租户未删除工单总数 |
| `statusCounts` | `TicketCountRespVO[]` | 按状态分布：固定按 `0..4` 顺序返回 5 行（数量为 0 也返回），`groupId` = 状态值，`groupName` = 状态名，`count` = 数量 |
| `categoryCounts` | `TicketCountRespVO[]` | 按分类分布：按数量倒序，含「未分类」（`groupId` 为 null）分组；`groupName` 取 `itsm_ticket_category.name`（同租户未删除才拼接，否则 null） |
| `avgResolveMinutes` | double | 平均处理时长（分钟）：`AVG(TIMESTAMPDIFF(SECOND, create_time, resolved_time)) / 60`，只算 `resolved_time` 非空的工单；无数据为 0 |
| `slaAchieveRate` | double | SLA 达成率（0~1）：分母 = `status = 4 且 sla_due_time 非空` 的工单数；分子 = 其中 `resolved_time IS NOT NULL AND resolved_time <= sla_due_time` 的工单数；分母为 0 时为 0 |
| `assigneeRanks` | `TicketAssigneeRankRespVO[]` | 按处理人排行：按 `assignee_id` 分组计数倒序取前 10（未分配不计入）；`assigneeNickname` 经基座 `AdminUserApi` 拼接（用户不存在为空） |

### 4.2 报表 Excel 导出

- `GET /admin-api/itsm/ticket/report/export`
- 权限：`itsm:report:export`；`@ApiAccessLog(operateType = EXPORT)`（前提 `yudao.access-log.enable`，local 为 false）
- 响应：二进制 Excel 文件流（基座 `ExcelUtils.write`：`Content-Type: application/vnd.ms-excel;charset=UTF-8`，`Content-Disposition: attachment;filename=<UTF-8 编码后的 工单报表.xls>`）。
- 内容：把 `summary` 的指标拍平成三列（`指标` / `分组` / `数值`）——`TicketReportExcelVO`。

---

## 5. SLA 规则 · `SlaRuleController`（`/admin-api/itsm/sla-rule`）

| # | 方法 & 路径 | 权限 | 请求 | 响应 | 说明 |
|---|---|---|---|---|---|
| 5.1 | `POST /admin-api/itsm/sla-rule/create` | `itsm:sla:update` | JSON `SlaRuleSaveReqVO`：`categoryId` long 必填、`priority` int 必填（1..4）、`durationMinutes` int 必填（1..525600）、`warnMinutesBefore` int 必填（0..525600） | `CommonResult<Long>` 规则编号 | 同一租户下 `(categoryId, priority)` 唯一，重复抛 `1_070_001_001`；数据库 `uk_sla_rule_tenant_category_priority` 兜底并发 |
| 5.2 | `PUT /admin-api/itsm/sla-rule/update` | `itsm:sla:update` | JSON `SlaRuleSaveReqVO`（`id` 必填） | `CommonResult<Boolean>` | 规则不存在 `1_070_001_000`；改 `(categoryId, priority)` 需保持唯一；**只影响之后创建的工单**（历史工单的 `sla_due_time` 是建单快照） |
| 5.3 | `DELETE /admin-api/itsm/sla-rule/delete?id={id}` | `itsm:sla:update` | query `id` | `CommonResult<Boolean>` | 逻辑删除（`deleted = 1`）；已删除规则不再参与新建工单的 SLA 计算，也不阻塞同 `(categoryId, priority)` 重建 |
| 5.4 | `GET /admin-api/itsm/sla-rule/get?id={id}` | `itsm:sla:query` | query `id` | `CommonResult<SlaRuleRespVO>` | 不存在时 `data` 为 `null` |
| 5.5 | `GET /admin-api/itsm/sla-rule/list` | `itsm:sla:query` | 无 | `CommonResult<List<SlaRuleRespVO>>` | 规则数量少，不分页，按 `id ASC` 返回全部 |

`SlaRuleRespVO` 字段：`id`、`categoryId`、`priority`、`durationMinutes`、`warnMinutesBefore`、`createTime`。

**SLA 扫描**（`SlaScanJob`，非 HTTP 接口）：Quartz `infra_job.handler_name = slaScanJob`，cron `0 */1 * * * ?`（每分钟），带 `@TenantJob` 按租户逐个执行 `SlaService.scanOnce(now)`：
- 只扫 `sla_due_time IS NOT NULL AND resolved_time IS NULL AND status NOT IN (3, 4)` 的工单（待验收暂停、已关闭停表）；
- 已超时：`sla_due_time < now AND sla_status <> 2` → `sla_status = 2` + 通知；
- 即将超时：`sla_due_time ∈ [now, now + 工单匹配规则的 warn_minutes_before] AND sla_status = 0` → `sla_status = 1` + 通知；
- 通知对象：有处理人 → 处理人 + 处理人部门负责人；未分派 → 提交人 + 提交人部门负责人（建单快照 `reporter_dept_id`）；同一人去重；**不改派处理人**；
- 防重：CAS 条件更新（先到先得）+ `@Lock4j`（key 含级别）+ Redis 已通知标记 `itsm:sla:notified:{ticketId}:{level}`；
- 每批 `LIMIT 200`（可配 `yudao.itsm.sla.scan-batch-size`），按 `id` 游标推进。

---

## 6. 本地调试怎么拿 token

`application-local.yaml` 关闭了图片验证码（`yudao.captcha.enable: false`）并开启了模拟登录（`yudao.security.mock-enable: true`，`mockSecret` 默认 `test`）。

**方式 A：真实登录（推荐）**

```bash
curl -s -X POST http://127.0.0.1:48080/admin-api/system/auth/login \
  -H 'Content-Type: application/json' -H 'tenant-id: 1' \
  -d '{"username":"admin","password":"admin123"}'
# => { "code": 0, "data": { "userId": 1, "accessToken": "...", "refreshToken": "...", "expiresTime": ... } }
```

初始账号（`sql/mysql/ruoyi-vue-pro.sql` 种子数据，租户 1「芋道源码」）：
- `admin` / `admin123`（用户 1，`super_admin` 角色 1，部门 103 研发部门，负责人是用户 104）
- `yudao`（用户 100，角色 1+2，部门 104 市场部门）
- `yuanma`（用户 103，`super_admin` 角色 1，部门 106 财务部门，**负责人就是自己** —— 单账号演示用它）
- `test`（用户 104，普通角色 2，部门 107 运维部门，负责人是用户 1=admin）
- `yudao` / `yuanma` / `test` 的密码种子哈希未匹配常见默认值（`admin123` / `123456` 等都试过），**不要猜**，需要时在系统里重置；本地调试更快的办法是下面的 mock 登录。

**方式 B：mock 登录（仅 `mock-enable=true` 时，调试最快）**

```bash
curl -s http://127.0.0.1:48080/admin-api/itsm/ticket/page?pageNo=1&pageSize=10 \
  -H 'Authorization: Bearer test1' -H 'tenant-id: 1'
```
`test` + 用户编号 = 模拟用户（`test1` = admin，`test103` = yuanma，`test100` = yudao）。**线上必须关闭**（`--yudao.security.mock-enable=false`）。

**环境准备**（本地 MySQL + Redis）：

```bash
mysql -u root -p -e "CREATE DATABASE IF NOT EXISTS \`ruoyi-vue-pro\` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
mysql -u root -p ruoyi-vue-pro < sql/mysql/ruoyi-vue-pro.sql
mysql -u root -p ruoyi-vue-pro < sql/mysql/quartz.sql
mysql -u root -p ruoyi-vue-pro < sql/mysql/itsm.sql
# 启动（也可 IDE 运行 YudaoServerApplication）
mvn -pl yudao-server -am clean package -DskipTests
java -jar yudao-server/target/yudao-server.jar
# 启动后同步定时任务到 Quartz（否则 slaScanJob 不会被调度）：
curl -s -X POST http://127.0.0.1:48080/admin-api/infra/job/sync \
  -H 'Authorization: Bearer test1' -H 'tenant-id: 1'
```

**走一遍完整流程**（mock 登录，单账号 `test103` = 用户 `yuanma` 即可：他是 `super_admin`（角色 1），所在部门 106 的负责人就是他自己，所以 `assign` 任务也归他，无需改任何数据；真实环境请按组织架构配置部门负责人）：

```bash
BASE=http://127.0.0.1:48080/admin-api
H1=(-H 'Authorization: Bearer test103' -H 'tenant-id: 1' -H 'Content-Type: application/json')

# 1) 建 SLA 规则（分类 1 + 优先级 4 → 240 分钟解决，提前 30 分钟预警）
curl -s -X POST $BASE/itsm/sla-rule/create "${H1[@]}" -d '{"categoryId":1,"priority":4,"durationMinutes":240,"warnMinutesBefore":30}'

# 2) 建工单 → 返回 id；状态经监听器投影为 1 已分配
TICKET_ID=$(curl -s -X POST $BASE/itsm/ticket/create "${H1[@]}" \
  -d '{"title":"登录失败","content":"无法登录系统","categoryId":1,"priority":4}' | python -c "import sys,json;print(json.load(sys.stdin)['data'])")

# 3) 分派给用户 103（自己；生产里填真实处理人）
curl -s -X POST $BASE/itsm/ticket/assign "${H1[@]}" -d "{\"id\":$TICKET_ID,\"assigneeId\":103}"
# 4) 接单（1 → 2）
curl -s -X POST $BASE/itsm/ticket/accept "${H1[@]}" -d "{\"id\":$TICKET_ID}"
# 5) 处理完成（2 → 3 待验收）
curl -s -X POST $BASE/itsm/ticket/complete "${H1[@]}" -d "{\"id\":$TICKET_ID}"
# 6) 验收通过（3 → 4 已关闭）
curl -s -X POST $BASE/itsm/ticket/acceptance "${H1[@]}" -d "{\"id\":$TICKET_ID}"
# 7) 详情 / 搜索 / 报表
curl -s "$BASE/itsm/ticket/get?id=$TICKET_ID" "${H1[@]}"
curl -s "$BASE/itsm/ticket/search?keyword=登录&status=4" "${H1[@]}"
curl -s "$BASE/itsm/ticket/report/summary" "${H1[@]}"
```

> 用 `admin`（`test1`）走会在第 3 步失败：admin 的部门 103 的负责人是用户 104（普通角色 2，没有 `itsm:ticket:update`），分派任务落在 104 身上。admin 自己权限够（过得了 `@PreAuthorize`），但 Flowable 任务审批人校验 `validateTask` 会抛 `TASK_OPERATE_FAIL_ASSIGN_NOT_SELF` → 返回业务错误码 `1_009_005_001`（HTTP 200，`msg` = 「操作失败，原因：该任务的审批人不是你」）；换成用户 104 调则是 `code = 403`（缺 `itsm:ticket:update`）。这也是为什么示例改用 `yuanma`（部门 106，负责人 = 自己）。

> 上面这组 curl **没有在编写文档的机器上对真实服务跑过**（本机 Docker 未运行、Redis 未启动，无法起 yudao-server）；
> 接口路径、参数、权限来自 Controller / VO 源码，SQL 与状态投影逻辑由 403 个单测 + H2 集成测试验证；请以实际运行为准，发现不符请提 issue。

---

## 7. 接口与代码对照

| Controller | 路径前缀 | 接口数 | 权限字符串 |
|---|---|---|---|
| `TicketController` | `/admin-api/itsm/ticket` | 4（create / page / get / update-status） | `itsm:ticket:create`、`itsm:ticket:query`、`itsm:ticket:update` |
| `TicketTaskController` | `/admin-api/itsm/ticket` | 6（assign / accept / complete / acceptance / reject-acceptance / reject-assignment） | `itsm:ticket:update` |
| `TicketSearchController` | `/admin-api/itsm/ticket` | 1（search） | `itsm:ticket:query` |
| `TicketReportController` | `/admin-api/itsm/ticket/report` | 2（summary / export） | `itsm:report:query`、`itsm:report:export` |
| `SlaRuleController` | `/admin-api/itsm/sla-rule` | 5（create / update / delete / get / list） | `itsm:sla:update`、`itsm:sla:query` |

共 18 个接口、7 个权限字符串（与 `sql/mysql/itsm.sql` 的 7 个按钮菜单一一对应）。

**没有接口的表 / 能力**（表在 DDL 里，代码未实现，见 README「已知限制」）：`itsm_ticket_category`（无分类 CRUD）、`itsm_ticket_comment`（无评论接口）、`itsm_ticket_attachment`（无附件接口）、`itsm_ticket_flow_log`（无流转日志写入 / 查询接口）；通知只有站内信落库（无 SSE 推送接口）。
