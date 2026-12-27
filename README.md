# ITSM 运维工单平台（基于芋道 yudao `master-jdk17` 基座）

> 一个**跑得起来的运维工单后端**：提交 → 分派 → 接单 → 处理 → 验收 → 关闭，全流程由 Flowable 驱动；SLA 定时扫描 + 站内信通知；工单搜索（`db` / `elasticsearch` 可开关）；工单报表 + Excel 导出；三级数据权限；Redis 详情缓存（击穿 / 穿透保护）；延迟关联深分页。
>
> 定位：**通用能力用基座，复杂业务自己写**。所有自研代码集中在 `yudao-module-itsm` 一个模块里；基座只动了 2 个 pom + `.gitignore`，**零 Java 源码改动**（见 [哪些是基座的、哪些是自研的](#哪些是基座的哪些是自研的)）。

- 设计文档：[`docs/superpowers/specs/2026-12-26-itsm-design.md`](docs/superpowers/specs/2026-12-26-itsm-design.md)
- 接口清单：[`docs/itsm-api.md`](docs/itsm-api.md)
- 数据库初始化脚本：[`sql/mysql/itsm.sql`](sql/mysql/itsm.sql)

---

## 目录

- [架构](#架构)
- [技术栈](#技术栈)
- [怎么跑](#怎么跑)
- [怎么验证（curl）](#怎么验证curl)
- [哪些是基座的、哪些是自研的](#哪些是基座的哪些是自研的)
- [可开关的通道](#可开关的通道)
- [关键设计决策](#关键设计决策)
- [测试](#测试)
- [已知限制 / 没做的事](#已知限制--没做的事)
- [目录结构](#目录结构)

---

## 架构

```mermaid
flowchart LR
    subgraph Client["调用方（无前端，curl / HTTP Client）"]
        C["/admin-api/**<br/>Authorization: Bearer + tenant-id"]
    end

    subgraph Server["yudao-server :48080（Spring Boot 3.5 / JDK 17）"]
        subgraph Itsm["yudao-module-itsm（自研，79 个 .java）"]
            TIC["TicketController<br/>TicketTaskController<br/>TicketSearchController<br/>TicketReportController<br/>SlaRuleController"]
            SVC["TicketServiceImpl（状态投影 / CAS / 缓存失效 / 事件）<br/>TicketFlowServiceImpl · TicketCacheService<br/>SlaServiceImpl · SlaNotifierImpl<br/>TicketSearchServiceDbImpl / EsImpl（条件装配）<br/>TicketReportServiceImpl · TicketNotifyServiceImpl"]
            MQ["事件发布器（条件装配）<br/>Local / Redis Streams / RabbitMQ"]
            JOB["Quartz JobHandler<br/>slaScanJob · ticketEsSyncJob"]
            FL["TicketFlowListener（FlowableEventListener）<br/>状态投影：TASK_CREATED / 流程 APPROVE"]
            DP["ItsmTicketDataPermissionRule<br/>三级可见范围（自研 DataPermissionRule）"]
            MAP["TicketMapper · SlaRuleMapper<br/>TicketEsMapper（Easy-ES，可选）"]
        end

        subgraph Base["基座（yudao-framework / system / infra / bpm，0 源码改动）"]
            SEC["Spring Security + RBAC（@PreAuthorize / @ss）"]
            BPM["yudao-module-bpm：Flowable 8.0<br/>BpmProcessInstanceApi · BpmTaskUpdateService"]
            PROT["@Idempotent · @Lock4j · @DataPermission 框架"]
            NOTIFY["NotifySendService（站内信模板）"]
            MQBASE["RedisMQTemplate · RabbitTemplate"]
            EXCEL["ExcelUtils（Fesod）"]
            TENANT["TenantBaseDO + 租户拦截器"]
        end
    end

    subgraph Infra["基础设施（docker-compose 只含前两个）"]
        MySQL[("MySQL 8<br/>ruoyi-vue-pro")]
        Redis[("Redis 7<br/>缓存 / 锁 / 已通知标记 / Redis Streams")]
        ES[("Elasticsearch 7/8 + IK<br/>可选：search.mode=elasticsearch")]
        RMQ[("RabbitMQ<br/>可选：mq.mode=rabbitmq")]
    end

    C --> TIC --> SVC
    SVC --> BPM
    SVC --> MAP --> MySQL
    SVC --> PROT
    SVC --> NOTIFY --> MySQL
    SVC --> MQ
    MQ -. "local（默认）：ApplicationEventPublisher 同步" .-> SVC
    MQ -. "redis：Streams itsm_ticket_events" .-> Redis
    MQ -. "rabbitmq：topic itsm.ticket.exchange" .-> RMQ
    FL --> MAP
    BPM --> FL
    JOB --> SVC
    SEC --> TIC
    DP --> MAP
    MAP -. "es 模式" .-> ES
    SVC --> EXCEL
    SVC --> TENANT
    SVC --> Redis
```

**一次工单流转发生了什么**（以「分派」为例）：

1. `POST /admin-api/itsm/ticket/assign` → `TicketTaskController` 经 `@PreAuthorize` 校验 `itsm:ticket:update` 权限；
2. `TicketServiceImpl#assignTicket` 调基座 `BpmTaskUpdateService#approveTask`（带 `nextAssignees={handle:[处理人]}`）推进 Flowable → Flowable 触发 `TASK_CREATED(handle)`；
3. `TicketFlowListener`（实现 `FlowableEventListener`，被基座 `BpmFlowableConfiguration` 自动注册）收到事件 → 按 `processInstanceId` 找到工单（首笔 `assign` 事件早于 `processInstanceId` 回写，用流程 `businessKey` 兜底）→ 条件更新投影状态；
4. `TicketServiceImpl` 写回 `assignee_id`、清 `accepted_time`、删详情缓存 `itsm:ticket:{tenantId}:{id}`；
5. 事务提交后发布 `ticket_assigned` 事件 → 消费端（`TicketEventProcessor`）重读工单 → `TicketNotifyServiceImpl` 发站内信 `itsm_ticket_assigned` 给处理人（`search.mode=elasticsearch` 时同时 upsert ES 索引）。

---

## 技术栈

| 项 | 值 | 来源 |
|---|---|---|
| JDK | 17 | 基座要求（`master-jdk17` 分支） |
| Spring Boot | 3.5.16 | `pom.xml` |
| 基座版本 | `YunaiV/ruoyi-vue-pro` `2026.11-SNAPSHOT`（MIT） | `yudao-dependencies` |
| 工作流 | Flowable 8.0.0（基座 `yudao-module-bpm`） | 基座 |
| ORM | MyBatis-Plus（基座 `yudao-spring-boot-starter-mybatis`） | 基座 |
| 数据库 | MySQL 8（本地 / docker-compose `mysql:8.0`） | — |
| 缓存 / 锁 / MQ(可选) | Redis 7、Redisson（Lock4j 2.2.7）、Redis Streams | 基座 starter |
| 搜索(可选) | Easy-ES 3.0.2（ES 7/8，IK 分词） | 基座 starter |
| 消息(可选) | RabbitMQ（`spring-boot-starter-amqp`） | 基座约定 |
| 定时任务 | Quartz（基座 `yudao-spring-boot-starter-job`，JDBC JobStore） | 基座 |
| Excel | Fesod（基座 `yudao-spring-boot-starter-excel`） | 基座 |
| 保留模块 | `yudao-dependencies` / `yudao-framework` / `yudao-server` / `yudao-module-system` / `yudao-module-infra` / `yudao-module-bpm` / **`yudao-module-itsm`（新建，自研）** | — |

> 基座改动只有 3 处，全部是配置 / 依赖，没有一行基座 Java 源码被改：
> `pom.xml`（`<module>yudao-module-itsm</module>`）、`yudao-server/pom.xml`（加 `yudao-module-itsm` 依赖）、`.gitignore`（加 `.flattened-pom.xml`）。`yudao-module-bpm` 的启用已在基座初始化提交 `4c46416` 完成。

---

## 怎么跑

> 本次交付**不包含管理端前端**（`yudao-ui-admin-vue3` 未引入，见[已知限制](#已知限制--没做的事)）。所有功能通过 `/admin-api/**` 接口验证（curl / Postman / Apifox 均可）。

### 方式一：docker-compose 一键（MySQL 8 + Redis 7 + 后端）

前置：本机有 Docker（compose v2）和 JDK 17 + Maven。**Dockerfile 只拷贝 jar，不在容器里编译**，所以要先打包：

```bash
# 1) 打包（产出 yudao-server/target/yudao-server.jar）
mvn -pl yudao-server -am clean package -DskipTests

# 2) 起 mysql + redis + server（首次启动 MySQL 会把 3 个 SQL 按 01/02/03 顺序导入）
docker compose up -d --build

# 3) 看日志 / 等健康检查
docker compose logs -f server
curl http://127.0.0.1:48080/actuator/health

# 4) 启动后同步一次定时任务到 Quartz（否则 SLA 扫描任务没有被调度）
curl -s -X POST http://127.0.0.1:48080/admin-api/infra/job/sync \
  -H 'Authorization: Bearer test1' -H 'tenant-id: 1'

# 停止 / 清库重来（-v 会删数据卷，下次重新初始化 SQL）
docker compose down
docker compose down -v
```

`docker-compose.yml` 要点：

- **只起 MySQL + Redis + yudao-server**（设计文档 §6.10）。默认 `search.mode=db`、`mq.mode=local`，不需要 ES / RabbitMQ 容器；
- MySQL 初始化脚本用**单文件 bind mount + 数字前缀**挂载（`01-ruoyi-vue-pro.sql` → `02-quartz.sql` → `03-itsm.sql`）：`docker-entrypoint-initdb.d` 按文件名字典序执行，而 `itsm.sql` 依赖基座表（`system_menu` / `system_role_menu` / `system_notify_template` / `infra_job`）和 Quartz 表，必须最后执行；直接挂载 `./sql/mysql` 目录会按 `itsm / quartz / ruoyi-vue-pro` 顺序跑而失败。数据卷非空时 initdb 不会重跑；
- `server` 构建上下文是 `./yudao-server`（`yudao-server/Dockerfile` 里 `COPY ./target/yudao-server.jar` 是相对上下文根的），镜像 `itsm-server:local`；端口 `48080:48080`；
- 容器内通过环境变量覆盖 Spring 配置（`SPRING_DATASOURCE_DYNAMIC_DATASOURCE_MASTER_URL=jdbc:mysql://mysql:3306/...`、`SPRING_DATA_REDIS_HOST=redis`），profile 仍是 `local`（验证码关闭、`mock-enable=true`）；
- 宿主机端口刻意避开常用的 3306 / 6379（本机常已有 MySQL / Redis 服务占用）：MySQL 映射到 `13306`、Redis 映射到 `16379`，需要从宿主机用客户端连容器时分别加 `-P 13306` / `-p 16379`；容器内 `server` 走服务名 `mysql:3306` / `redis:6379`，不受影响；
- 要打开可选的 ES / RabbitMQ 分支，见[可开关的通道](#可开关的通道)，用 `server.environment.ARGS` 传 `--gateway.itsm.search.mode=elasticsearch --easy-es.address=<host>:9200` 等参数。

> ⚠️ **验证状态**：`docker compose config`（v5.5.1）校验通过；但编写本文的机器 Docker Desktop 未运行，**`docker compose up` 未实际执行过**。SQL 三件套已在真实 MySQL 8.4.4 上按 01→02→03 顺序验证通过（见[已知限制](#已知限制--没做的事)）。

### 方式二：本地跑（本机已有 MySQL + Redis）

```bash
# 1) 建库 + 按顺序导入 3 个 SQL（基座 → Quartz → ITSM）
mysql -u root -p -e "CREATE DATABASE IF NOT EXISTS \`ruoyi-vue-pro\` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
mysql -u root -p ruoyi-vue-pro < sql/mysql/ruoyi-vue-pro.sql
mysql -u root -p ruoyi-vue-pro < sql/mysql/quartz.sql
mysql -u root -p ruoyi-vue-pro < sql/mysql/itsm.sql     # 幂等，可重复执行

# 2) 对齐本机连接配置（默认见 yudao-server/src/main/resources/application-local.yaml：
#    MySQL 127.0.0.1:3306/ruoyi-vue-pro root/123456；Redis 127.0.0.1:6379 无密码；端口 48080）
# 3) 启动（二选一）
mvn -pl yudao-server -am clean package -DskipTests
java -jar yudao-server/target/yudao-server.jar          # 或 IDE 运行 YudaoServerApplication

# 4) 同步定时任务（同 compose 方式第 4 步）
```

- `sql/mysql/itsm.sql` 内容：6 张自研表（`itsm_ticket` / `itsm_ticket_category` / `itsm_sla_rule` / `itsm_ticket_comment` / `itsm_ticket_attachment` / `itsm_ticket_flow_log`）+ 4 个站内信模板 + 11 条菜单（1 目录 + 3 菜单 + 7 按钮，覆盖 7 个权限字符串）+ 11 条 `system_role_menu`（授权给租户 1 的 `super_admin`，role_id=1）+ 2 条 `infra_job`（`slaScanJob` 开启、`ticketEsSyncJob` 暂停）。全部幂等（`IF NOT EXISTS` / `INSERT ... WHERE NOT EXISTS`）；
- 租户 1（芋道源码）`package_id = 0` 是系统租户，不受套餐限制；**其它租户**（121/122/166 等，套餐 111/114）要看到 ITSM 菜单，需要把菜单 id `26000..26016` 加进 `system_tenant_package.menu_ids`（基座「租户套餐」界面维护）；
- 流程定义 `itsm_ticket_flow` 不需要 SQL：`TicketFlowDefinitionInitializer`（`ApplicationRunner`）启动时按租户幂等部署 `bpmn/itsm_ticket_flow.bpmn20.xml`；
- `local` profile 的 `application-local.yaml` 里虽然有 RabbitMQ 地址配置，但默认 `mq.mode=local` 下 `RabbitAutoConfiguration` 是懒连接，**不会去连 5672**（有 `RabbitAutoConfigurationLocalModeTest` 守护）。

### 账号与登录

| 账号 | 密码 | 用户编号 | 角色 | 部门（负责人） | 说明 |
|---|---|---|---|---|---|
| `admin` | `admin123` | 1 | 1 `super_admin` | 103 研发部门（负责人 104） | 租户 1 超级管理员；**走「分派」时需要 103 的负责人身份，见下方说明** |
| `yudao` | 种子哈希未匹配到常见默认密码 | 100 | 1 + 2 | 104 市场部门（无负责人） | — |
| `yuanma` | 同上 | 103 | 1 `super_admin` | 106 财务部门（**负责人就是 103 自己**） | **单账号演示用它**（`test103`），自己建单 → 自己分派 → 自己接单 → 自己验收 |
| `test` | 同上 | 104 | 2 普通角色 | 107 运维部门（负责人 1=admin） | `data_scope=2`（仅本人） |

> `admin` / `admin123` 已用 BCrypt 对种子哈希 `$2a$04$.vd8nPe...` 校验通过；其余账号的种子哈希不对应常见默认密码，**不要猜**，需要时在系统里重置。
> 租户编号：`tenant-id: 1`。
>
> ⚠️ **分派节点的候选人是「发起人所在部门的第 1 级负责人」**（BPMN `candidateStrategy=37`）。所以：
> - 用 `yuanma`（部门 106，负责人就是自己）→ 分派任务归自己，单账号可以走完整个流程；
> - 用 `admin`（部门 103，负责人是用户 104）→ 分派任务归用户 104（`assign` 任务的 assignee = 104）。admin 有 `itsm:ticket:update` 权限，所以 `@PreAuthorize` 会放行，但 Flowable 审批人校验（`validateTask`）发现任务处理人不是 admin → 返回业务错误码 `1_009_005_001`（`TASK_OPERATE_FAIL_ASSIGN_NOT_SELF`，`msg` = 「操作失败，原因：该任务的审批人不是你」；HTTP 仍是 200，见 [`docs/itsm-api.md` 开头](docs/itsm-api.md)的「HTTP 状态永远是 200」）；换成用户 104 来调则因它只有普通角色 2、没有 `itsm:ticket:update`，返回 `code = 403`（「没有该操作权限」）。要么换 `yuanma`，要么演示前临时执行 `UPDATE system_dept SET leader_user_id = 1 WHERE id = 103;`（若要让用户 104 当处理人，还需给角色 2 授权 ITSM 菜单 / `itsm:ticket:update`）。
>
> 想让「普通角色」也能看到 / 操作 ITSM，需要给角色 2 授权：`system_role_menu` 里加 `role_id=2, tenant_id=1, menu_id in (26000..26016)`（基座「角色管理 → 分配菜单」界面勾选即可）。注意普通角色 `data_scope=2`（仅本人）只能看到自己提交 / 处理的工单，而报表是租户级全量（见[关键设计决策](#关键设计决策)第 7 条）。

`local` profile 下两种拿 token 的方式（详见 [`docs/itsm-api.md` §6](docs/itsm-api.md#6-本地调试怎么拿-token)）：

```bash
# A. 真实登录（local 关闭了图片验证码）
curl -s -X POST http://127.0.0.1:48080/admin-api/system/auth/login \
  -H 'Content-Type: application/json' -H 'tenant-id: 1' \
  -d '{"username":"admin","password":"admin123"}'
# → data.accessToken，之后带 Authorization: Bearer <accessToken>

# B. mock 登录（local 的 yudao.security.mock-enable=true：token = mockSecret("test") + 用户编号）
#    test1 = 模拟用户 1（admin），test100 = 模拟用户 100（yudao）—— 只能在本地/测试用，线上必须 --yudao.security.mock-enable=false
curl -s "http://127.0.0.1:48080/admin-api/itsm/ticket/page?pageNo=1&pageSize=10" \
  -H 'Authorization: Bearer test1' -H 'tenant-id: 1'
```

---

## 怎么验证（curl）

完整接口与请求/响应字段见 [`docs/itsm-api.md`](docs/itsm-api.md)。最小闭环（mock 登录，**单账号 `test103` = 用户 `yuanma` 即可走完**：他是 `super_admin`（角色 1），且所在部门 106 的负责人就是他自己（`system_dept.leader_user_id = 103`），所以分派任务也归他，不需要改任何数据）：

```bash
BASE=http://127.0.0.1:48080/admin-api
H=(-H 'Authorization: Bearer test103' -H 'tenant-id: 1' -H 'Content-Type: application/json')

# 1) 启动后同步一次定时任务（让 slaScanJob 进 Quartz）
curl -s -X POST $BASE/infra/job/sync "${H[@]}"

# 2) SLA 规则：分类 1 + 优先级 4 → 240 分钟内解决，提前 30 分钟预警
curl -s -X POST $BASE/itsm/sla-rule/create "${H[@]}" \
  -d '{"categoryId":1,"priority":4,"durationMinutes":240,"warnMinutesBefore":30}'

# 3) 建工单（状态经 Flowable 监听器同步投影为 1 已分配）→ 取 id
ID=$(curl -s -X POST $BASE/itsm/ticket/create "${H[@]}" \
  -d '{"title":"登录失败","content":"无法登录系统","categoryId":1,"priority":4}' \
  | python -c "import sys,json;print(json.load(sys.stdin)['data'])")

# 4) 分派给用户 103 自己（生产里这里填真实的处理人）
curl -s -X POST $BASE/itsm/ticket/assign "${H[@]}" -d "{\"id\":$ID,\"assigneeId\":103}"
# 5) 接单（1 → 2 处理中，写 accepted_time）
curl -s -X POST $BASE/itsm/ticket/accept "${H[@]}" -d "{\"id\":$ID}"
# 6) 处理完成（2 → 3 待验收，写 resolved_time）
curl -s -X POST $BASE/itsm/ticket/complete "${H[@]}" -d "{\"id\":$ID}"
# 7) 提交人（也是 103）验收通过（3 → 4 已关闭）
curl -s -X POST $BASE/itsm/ticket/acceptance "${H[@]}" -d "{\"id\":$ID}"

# 8) 详情 / 搜索 / 报表 / 导出
curl -s "$BASE/itsm/ticket/get?id=$ID" "${H[@]}"
curl -s "$BASE/itsm/ticket/search?keyword=登录&status=4" "${H[@]}"
curl -s "$BASE/itsm/ticket/report/summary" "${H[@]}"
curl -s -o report.xls "$BASE/itsm/ticket/report/export" "${H[@]}"
```

用 admin（`test1`）走也可以，但**分派那一步会失败**：admin 的部门是 103，103 的负责人是用户 104（只有普通角色 2，没有 `itsm:ticket:update`），所以 `assign` 任务落在 104 身上。admin 自己有权限、请求能通过 `@PreAuthorize`，但 Flowable 任务审批人校验（`validateTask`）会拒绝 → 返回业务错误码 `1_009_005_001`（`TASK_OPERATE_FAIL_ASSIGN_NOT_SELF`，「操作失败，原因：该任务的审批人不是你」，HTTP 仍是 200）。要么改用 `test103`（上面这组），要么先把 `system_dept` 里 103 的负责人临时改成 1（仅演示环境）：
```sql
UPDATE system_dept SET leader_user_id = 1 WHERE id = 103;
```

- 站内信：分派后处理人 103 会收到 `itsm_ticket_assigned` 站内信（示例第 4 步 `assigneeId: 103`；基座接口 `GET /admin-api/system/notify-message/my-page`）；
- SLA 扫描：`infra_job` 里的 `slaScanJob` 每分钟跑一次（`0 */1 * * * ?`），也可在「基础设施 → 定时任务」手动触发一次，或调用 `PUT /admin-api/infra/job/trigger?id=<jobId>`（权限 `infra:job:trigger`，admin 有全部菜单）；
- 权限校验：`GET /admin-api/system/auth/get-permission-info` 会返回 ITSM 菜单树（`ITSM 工单 / 工单管理 / 报表 / SLA 规则`）。

> ⚠️ 上面这组 curl **没有在编写文档的机器上对真实服务跑过**（Docker 未运行、本机 Redis 未启动，起不了 yudao-server）；接口路径与权限来自 Controller 源码，SQL 在真实 MySQL 8.4 验证过，状态投影 / SLA / 缓存 / 权限由 403 个测试（含 Flowable 真引擎 H2 集成）验证。第一次跑如有不符请以实际为准。

---

## 哪些是基座的、哪些是自研的

> 这是面试官第一个会问的问题。**不要给自己写的东西贴「用了 XX 技术」的标签，也别把底座的功劳写成自己的。**
> 「自研」= 有一段自己能讲清取舍的代码（在 `yudao-module-itsm`）；「基座」= 配置 / 注解后直接可用，不算自研。

| 能力 | 谁在承重 | 基座提供什么（用到的类 / 注解） | 自研什么（在哪） |
|---|---|---|---|
| 工作流引擎 | 引擎=**基座**；流程定义 + 状态投影 + 接单动作=**自研** | `yudao-module-bpm`（Flowable 8.0.0）：`BpmProcessInstanceApi`、`BpmTaskUpdateService`、`BpmTaskQueryService`、`BpmProcessInstanceStatusEvent`、`@TenantJob` 等 | `bpmn/itsm_ticket_flow.bpmn20.xml`（流程定义 key `itsm_ticket_flow`）；`TicketFlowListener`（`FlowableEventListener` + `BpmProcessInstanceStatusEventListener`，状态投影 + 幂等）；`TicketFlowServiceImpl`（发起流程）；`TicketServiceImpl` 6 个流转动作（分派 / 接单 / 处理完成 / 验收 / 验收驳回 / 退回重分派）；`TicketFlowDefinitionInitializer`（启动按租户幂等部署流程定义） |
| SLA | **自研** | Quartz 容器：`JobHandler` 接口、`JobHandlerInvoker`（按 bean 名取 handler、`@DisallowConcurrentExecution`）、`@TenantJob` | `SlaScanJob`（`@Component("slaScanJob")`）；`SlaServiceImpl`（双计时口径 + 游标 `LIMIT` 分批 + CAS 标记）；`SlaNotifyDispatcher`（`@Lock4j` 锁「通知」一步）；`SlaNotifierImpl`（处理人 + 部门负责人解析，`AdminUserApi` / `DeptApi`）；`SlaNotifiedMarkerRedisImpl`（已通知标记）；`SlaRuleController` / `SlaServiceImpl` 规则 CRUD |
| 全文搜索 | 框架=**基座**；双实现 + 开关 = **自研** | `yudao-spring-boot-starter-elasticsearch`（Easy-ES 3.0.2，`@EsMapperScan` 扫 `*.dal.es`） | `TicketSearchService` 接口 + `TicketSearchServiceDbImpl`（MP `LIKE` 嵌套 OR）/ `TicketSearchServiceEsImpl`（Easy-ES `pageQuery`）；`TicketEsDO` / `TicketEsMapper`；`TicketEsQueryBuilder`（DSL 构建，显式租户 + 数据权限）；`TicketSearchModeValidator`（非法值 / ES 不可达 fail fast）；`TicketSearchIndexService`（upsert / delete / 全量 syncAll） |
| MQ 异步事件 | 通道=**基座**；事件设计 + 消费者 = **自研** | `RedisMQTemplate`（Redis Streams：消费者组 + pending 重发 + 清理任务）、`RabbitTemplate` / `@RabbitListener`（`spring-boot-starter-amqp`）、`ApplicationEventPublisher` | `gateway.itsm.mq.mode` 三选一：`LocalTicketEventPublisher` / `RedisTicketEventPublisher`（Stream `itsm_ticket_events`）/ `RabbitTicketEventPublisher`（exchange `itsm.ticket.exchange`，routing key `itsm.ticket.event`）+ 对应 `TicketEventListener` / `TicketEventRedisStreamListener` / `TicketRabbitEventListener`；`TicketEvent` / `TicketEventProcessor`（通知 + 索引，按 ticketId 重读库）；`TicketMqModeValidator`（非法值 + rabbitmq 可达性 fail fast） |
| Redis 缓存（工单详情） | **自研** | `@Lock4j`（lock4j-redisson 2.2.7）、`StringRedisTemplate` | `TicketCacheService`（key `itsm:ticket:{tenantId}:{id}`，TTL 5min，空值标记 `__NULL__` 30s 防穿透，写时失效 afterCommit 删除，基础设施异常降级 DB）；`TicketCacheLoader`（`@Lock4j` 锁 `itsm:ticket:lock:{id}` + 二次检查，击穿保护）；`TicketCacheStore` / `TicketCacheStoreRedisImpl` |
| RBAC / 登录 / 权限 | **基座** | `yudao-module-system`：`/system/auth/login`、`@PreAuthorize("@ss.hasPermission('...')")`、`PermissionServiceImpl`、`system_menu` / `system_role_menu`、`get-permission-info` | 只在上面挂数据：`sql/mysql/itsm.sql` 的 11 条菜单 + 11 条 role_menu，7 个权限字符串 `itsm:ticket:query/create/update`、`itsm:report:query/export`、`itsm:sla:query/update` |
| 数据权限 | 框架=**基座**；三级可见范围规则=**自研** | `yudao-spring-boot-starter-biz-data-permission`：`@DataPermission`、`DataPermissionRule`、`DeptDataPermissionRespDTO`、`DataPermissionUtils`、MyBatis `DataPermissionInterceptor` | `ItsmTicketDataPermissionRule implements DataPermissionRule`：`all` → 不过滤；`self` → `(reporter_id = 我 OR assignee_id = 我)`（基座默认规则是单列，做不到 OR）；`deptIds` → `reporter_dept_id IN (...)`；多角色取并集；`getCurrentUserScope()` + `isVisible(TicketDO)` 给缓存 / ES 路径复用同一口径 |
| 多租户 | **基座** | `TenantBaseDO`、租户拦截器（自动加 `tenant_id`）、`@TenantIgnore` / `TenantUtils`、`@TenantJob` | 6 张表都带 `tenant_id`；缓存 key 带 `tenantId`；ES 查询 / DSL 显式带 `tenantId` + `TenantSearchGuard`；无租户上下文不缓存 |
| 定时任务 | 容器=**基座**；扫描逻辑=**自研** | `yudao-spring-boot-starter-job`（Quartz，JDBC JobStore，`QRTZ_*` 表）、`infra_job` 管理界面 / 接口、`POST /infra/job/sync` | `SlaScanJob`、`TicketEsSyncJob`；`sql/mysql/itsm.sql` 的 2 条 `infra_job` |
| 分页 | 分页封装=**基座**；延迟关联 SQL=**自研** | `BaseMapperX.selectPage`、`PageParam` / `PageResult` | `TicketMapper#selectPageByDeferredJoin` / `selectCountByDeferredJoin`（`JOIN (SELECT id ... LIMIT ?, ?)`）；`TicketServiceImpl#isDeepPage`（offset > 1000 且无 keyword / createTime 才走延迟关联） |
| 幂等 | **基座** | `yudao-spring-boot-starter-protection`：`@Idempotent`、`IdempotentRedisDAO`、`UserIdempotentKeyResolver` | 只在 `TicketController#createTicket` 上挑了个 keyResolver（`UserIdempotentKeyResolver`，同用户 5s 内相同请求拒绝）；**没有自己写 SETNX** |
| 并发控制 | **自研** | — | CAS 条件更新：`TicketMapper#updateStatus` / `accept` / `updateStatusIfNotEqual` / `markSlaWarning` / `markSlaOverdue` / `close` 等；Flowable 状态投影用 `UPDATE ... WHERE status <> ?` 防事件重放 |
| 通知 | 渠道=**基座**；模板参数 + 接收人规则=**自研** | `yudao-module-system` `NotifySendService#sendSingleNotifyToAdmin`、`system_notify_template` 模板表 | 4 个模板（`itsm_ticket_assigned` / `itsm_ticket_rejected` / `itsm_sla_warning` / `itsm_sla_overdue`，含 `params` 声明）+ `TicketNotifyServiceImpl`（参数组装、接收人选择、失败吞异常只记日志）+ `SlaNotifierImpl`（处理人 + 部门负责人，未分派时提交人 + 提交人部门负责人）+ `TicketNotifyTemplateSqlTest`（代码参数 vs SQL 声明契约测试） |
| 报表 / Excel | Excel 封装=**基座**；统计 SQL + 导出列=**自研** | `ExcelUtils.write`（Fesod）、`@ExcelProperty`、`@ApiAccessLog(operateType = EXPORT)` | `TicketReportServiceImpl` 5 个指标（总量、按状态、按分类含未分类、平均处理时长、SLA 达成率、按处理人 Top10）+ `TicketMapper` 注解 SQL（`LEFT JOIN`、`TIMESTAMPDIFF`、`COALESCE(SUM(CASE ...))`）+ `TicketReportController` `/summary` `/export` + `TicketReportExcelVO` |
| SSE 实时推送 | **未做**（可选） | 基座有 `SseController` / `SseSenderApi` | 未接入，通知只落站内信 |
| 限流 | **未用** | 基座 `@RateLimiter` 可用 | 没有接口标注 `@RateLimiter`（设计文档 §6.8.3 写的是「标一个即可」，本轮只做了 `@Idempotent`，见已知限制） |

**基座改动清单**（相对基座 `4c46416`）：`pom.xml`（+2 行模块声明）、`yudao-server/pom.xml`（+6 行 itsm 依赖）、`.gitignore`（+2 行 `.flattened-pom.xml`）。**新增文件**：`yudao-module-itsm/`（全部自研，79 个主类 / 43 个测试类）、`sql/mysql/itsm.sql`、`docker-compose.yml`、`README.md`、`docs/itsm-api.md`。**没有任何一行基座 Java 源码 / 配置文件被修改**。

**自研规模**：`yudao-module-itsm` 主代码 79 个 `.java`（约 6800 行，含注释），测试 43 个类、403 个用例。

---

## 可开关的通道

设计文档 §4.2：ES 和 RabbitMQ **允许「代码完整 + 可开关」**——默认走兜底实现，开关打开才用真组件。

| 能力 | 开关（配置项） | 默认 | 关闭时（默认） | 打开时 |
|---|---|---|---|---|
| 工单搜索 | `gateway.itsm.search.mode` | `db` | `TicketSearchServiceDbImpl`：MySQL `title LIKE %kw% OR content LIKE %kw%`（嵌套 AND 条件）+ `status` / `priority` / `createTime` 过滤；零外部依赖 | `TicketSearchServiceEsImpl`：Easy-ES `TicketEsMapper`（索引 `itsm_ticket`，`title`/`content` IK 分词 `IK_MAX_WORD` / `IK_SMART`，按相关度）；`TicketSearchIndexService` 装配（事件消费时 upsert / delete 索引）；`TicketEsSyncJob` 装配（全量兜底） |
| 异步事件（工单变更 → 通知 / 索引） | `gateway.itsm.mq.mode` | `local` | `LocalTicketEventPublisher`：Spring `ApplicationEventPublisher` **同步**发（`publishAfterCommit` 事务提交后），`@EventListener` 同步消费；零外部依赖 | `redis`：`RedisTicketEventPublisher` → 基座 `RedisMQTemplate` Redis Streams（Stream `itsm_ticket_events`，消费者组 + ack + pending 重发）<br/>`rabbitmq`：`RabbitTicketEventPublisher` → `RabbitTemplate` topic exchange `itsm.ticket.exchange`（routing key `itsm.ticket.event`，持久队列 `itsm.ticket.event.queue`） |

**启动校验（fail fast，不静默降级）**：

| 场景 | 行为 | 守护 |
|---|---|---|
| `search.mode` 配成 `db` / `elasticsearch` 以外的值（含 `DB` 大写、或配置项存在但值为空白如 `mode: ""`） | 启动失败，异常信息含非法值 / 配置项名与合法值 | `TicketSearchModeValidator`（`@Configuration` 构造期校验） |
| `search.mode=elasticsearch` 但 ES 不可达（`ping()` 调 `existsIndex` 抛异常） | 启动失败：`配置项 gateway.itsm.search.mode=elasticsearch，但 Elasticsearch 不可达；请确认 easy-es.address 配置且 ES 已启动` | `TicketSearchModeValidator#ticketSearchEsHealthCheck`（`SmartInitializingSingleton`） |
| `search.mode=elasticsearch` 但 ES 实现没装配（缺 starter / `easy-es.enable=false`） | 启动失败：提示未装配 `TicketSearchServiceEsImpl` | 同上 |
| `mq.mode` 配成 `local` / `redis` / `rabbitmq` 以外的值（含配置项存在但值为空白 `mode: ""`） | 启动失败，异常信息含非法值 / 配置项名与合法值 | `TicketMqModeValidator` 构造期校验 |
| `mq.mode=rabbitmq` 但 broker 不可达 / 没有 `RabbitTemplate` | 启动失败（`template.execute(channel -> true)` 探测）；**不降级到 local** | `TicketMqModeValidator#ticketMqModeHealthCheck` |
| `mq.mode=redis` 但 Redis 运行期故障 | **不在启动期探活**：发送失败由发布器吞异常记日志，pending 由基座 `RedisPendingMessageResendJob` 重投 | `TicketMqModeValidator` 注释说明 |
| `mq.mode=local` 时 RabbitMQ 没起 | 不会去连 5672（`RabbitAutoConfiguration` 懒连接） | `RabbitAutoConfigurationLocalModeTest` |

**ES / RabbitMQ 分支的验证边界（诚实说明，不进简历「数字」）**：

- 两条路径**只有「代码完整 + 单测」**：`TicketSearchModeSwitchTest`（`ApplicationContextRunner` 断言装配 / fail fast / 非法值）、`TicketSearchServiceEsImplTest`（mock `TicketEsMapper`）、`TicketEsQueryBuilderTest`（DSL 断言，含租户与数据权限）、`TicketSearchIndexServiceTest`、`TicketEsSyncJobTest`、`TicketMqModeSwitchTest`、`TicketEventPublisherTest`（三种发布器 mock）、`TicketEventProcessorTest`、`TicketEventWiringTest`、`RabbitAutoConfigurationLocalModeTest`；
- **未经真实 ES / RabbitMQ 容器联调**（本机无 Docker 运行环境，spec §6.10 / §11 已约定接受）；
- `docker-compose.yml` **不包含** ES / RabbitMQ 服务。打开方式：
  - ES 模式：准备 ES 7/8 + `analysis-ik`，给 server 加 `ARGS`（或本地启动参数）`--gateway.itsm.search.mode=elasticsearch --easy-es.address=<host>:9200`（可选 `--easy-es.username=... --easy-es.password=...`）；首次使用可 `PUT /admin-api/infra/job/update-status` 开启 `ticketEsSyncJob`（或手动触发）把存量工单同步进索引；
  - RabbitMQ 模式：准备 RabbitMQ，加 `--gateway.itsm.mq.mode=rabbitmq --spring.rabbitmq.host=<host> --spring.rabbitmq.username=... --spring.rabbitmq.password=...`。

---

## 关键设计决策

| # | 决策 | 为什么 / 代价 |
|---|---|---|
| 1 | **Flowable 是唯一状态权威**，`itsm_ticket.status` 只是投影 | 由 `TicketFlowListener` 监听 `TASK_CREATED`（`assign` → 1、`accept` → 3、`handle` 仅在当前 3 时 → 2）与流程 APPROVE 事件（→ 4）回写；Service 里不写 if-else 状态流转，避免「两套状态机打架」。所有投影是条件更新（`WHERE status <> ?` / `WHERE status = ?`），Flowable 重放事件影响 0 行，天然幂等；已关闭是终态，迟到事件不拉回 |
| 2 | **5 状态 + 接单动作**（`/accept`，1 → 2，写 `accepted_time`，不推进 Flowable） | Flowable 在处理节点上只有「任务创建」「任务完成」，没有「开始处理」事件；接单动作把「已分派未开工」和「处理中」分开，也让 SLA 口径有落点。命名上 `/accept` = 接单，`/acceptance` = 验收通过，刻意区分 |
| 3 | **SLA 按解决停表 + 待验收暂停 + 不改派** | 扫描只取 `sla_due_time IS NOT NULL AND resolved_time IS NULL AND status NOT IN (3, 4)`；已超时 `sla_due_time < now` → `sla_status = 2`；即将超时 `sla_due_time ∈ [now, now + 匹配规则 warn]` → `sla_status = 1`。超时只改 `sla_status` + 通知处理人及其部门负责人（未分派时提交人 + 提交人部门负责人），**不自动改派**（改派会污染「按处理人排行」报表口径）。防重三层：CAS 条件更新 → `@Lock4j`（key = 工单 id : 级别，`acquireTimeout=0` 抢不到就放弃，已有 CAS 成功者负责通知）→ Redis 已通知标记 `itsm:sla:notified:{ticketId}:{level}`（SETNX + 30 天 TTL） |
| 4 | **CAS 条件更新做并发控制，幂等交给底座 `@Idempotent`** | 状态流转 / 接单 / SLA 标记 / 关闭全部 `UPDATE ... WHERE status = ?`，防并发改乱；创建工单接口挂 `@Idempotent(timeout = 5, keyResolver = UserIdempotentKeyResolver)`，不自己写 SETNX。CAS 是「防并发改乱」，不是幂等 |
| 5 | **详情缓存 key = `itsm:ticket:{tenantId}:{id}`（⚠️ 偏离设计文档 §6.8.1 的 `itsm:ticket:{id}`）** | 设计文档原文是 `itsm:ticket:{id}`，但工单表继承 `TenantBaseDO`，DB 查询有租户拦截器而缓存路径绕过租户拦截器：只用 `id` 做 key 时租户 B 可读到租户 A 的缓存工单，还能用空值标记把租户 A 的工单「盖掉」30 秒。因此 key 带租户，**无租户上下文不读不写不删**，反序列化后再校验 `ticket.tenantId == 当前租户`（二次兜底）。评审 ruling 已记录此偏离（多租户隔离是硬约束）。缓存逻辑：TTL 5min、空值标记 `__NULL__` 30s（穿透）、miss 时 `@Lock4j` 锁 `itsm:ticket:lock:{id}`（锁 key 不带租户，只影响争用）+ double-check（击穿）、写时 `afterCommit` 删 key（不是更新）、Redis / 锁基础设施异常一律降级 DB 不阻断业务、缓存里永远是完整工单（数据权限由 `getTicket` 的 Java 侧 `isVisible` 校验） |
| 6 | **三级数据权限 + 自定义 `DataPermissionRule`** | 基座 `DeptDataPermissionRule` 一张表只能配一个部门列 + 一个用户列，做不到 `reporter_id = 我 OR assignee_id = 我`。自研 `ItsmTicketDataPermissionRule`：`all` → 无限制；`self` → OR 条件；部门（本部门 / 本部门及以下 / 指定部门）→ `reporter_dept_id IN (部门树)`（建单时快照，不实时 join 用户表——部门调整不改写历史工单）；多角色取并集；无登录用户 / 非管理员用户类型（Quartz SLA 扫描、Flowable 监听器、MQ 消费、缓存回源、报表）不拼条件，并通过 `@DataPermission(enable = false)` / `DataPermissionUtils.executeIgnore` 显式声明系统上下文；缓存命中路径与 ES 搜索在 Java 侧用同一口径（`isVisible` / `getCurrentUserScope()`）判定 |
| 7 | **报表是租户级全量统计（tenant-wide）** | `TicketReportServiceImpl` 类上 `@DataPermission(enable = false)`，不按工单三级可见范围过滤，用 `itsm:report:query` 权限单独控制。理由：报表是管理视角的租户汇总（按处理人排行、SLA 达成率），按个人可见范围过滤会导致数字失真、排行看不到别人。代价：普通角色拿到 `itsm:report:query` 即看全租户汇总，所以默认只授权给 `super_admin` |
| 8 | **搜索 / MQ 可开关**（见上节） | 默认零外部依赖；打开走真实实现；配置非法或组件不可达时启动失败，不静默降级 |
| 9 | **延迟关联深分页** | `offset > 1000` 且无 `keyword` / `createTime` 时走 `JOIN (SELECT id FROM itsm_ticket WHERE tenant_id = ? AND deleted = 0 [AND status = ?] [AND priority = ?] ORDER BY id DESC LIMIT ?, ?)` 再回表，避免 `LIMIT 100000, 20` 扫 100020 行；带关键词 / 时间范围退回普通分页（模糊 / 范围条件用不上覆盖索引，收益小且复杂） |
| 10 | **事件在事务提交后发（`publishAfterCommit`）** | 事务提交后才发事件，消费者重读库拿最新数据；发送失败只记日志（旁路，不回滚业务）。消费端按 `ticketId` 重读工单而不是用事件里的快照，避免 MQ 消息晚到导致通知内容与工单状态打架；索引 upsert 以工单 id 为 `_id` 幂等；通知发送失败吞异常（模板缺失 / 接收人无效不阻断） |
| 11 | **`itsm_ticket_rejected` 接收人 = 「谁需要重新处理就通知谁」** | 实施文档模板表写「被退回 → 通知提交人」；实际：验收驳回时处理人还在 → 通知处理人（提交人刚点的驳回，返工的是处理人）；处理人退回分派节点时 `assignee_id` 已清空 → 通知提交人。Task 8 评审 ruling 保留该行为，已在 `TicketNotifyServiceImpl` javadoc 记录 |
| 12 | **只做 `/admin-api`（管理端单端）** | 保留模块里没有 `yudao-module-member`，基座 `/app-api/**` 只认 MEMBER token；不建 `controller/app/`，不拉 member 回来 |
| 13 | **`itsm_sla_rule` 唯一键用「虚拟生成列」实现只对未删除行唯一** | `SlaRuleDO` 是逻辑删除；直接的 `UNIQUE (tenant_id, category_id, priority)` 会让「删规则 → 重建同分类同优先级」撞 1062。MySQL 8 没有部分索引，所以 `active_priority = IF(deleted = 1, NULL, priority)` 虚拟列 + `UNIQUE (tenant_id, category_id, active_priority)`：已删除行是 NULL 不参与唯一性，未删除行由数据库兜底并发创建 |
| 14 | **H2 测试 + MySQL 部署 SQL 分离** | 单测用 H2（`src/test/resources/sql/create_tables.sql`，MODE=MYSQL）+ 真 Flowable 引擎（H2 LEGACY 模式）；部署 SQL 单独在 `sql/mysql/itsm.sql`（utf8mb4、COMMENT、生成列、`ON UPDATE CURRENT_TIMESTAMP`）。`ruoyi-vue-pro.sql` 基座种子未改动 |

---

## 测试

```bash
# 模块测试（403 用例；需要 JDK 17，无外部依赖：H2 内存库 + mock，不需要 MySQL / Redis）
mvn -B -q -pl yudao-module-itsm test

# 整体编译（含 yudao-server）
mvn -B -q -pl yudao-server -am compile -DskipTests
```

**当前：403 个用例全部通过**（`yudao-module-itsm` 43 个测试类）。不追求覆盖率数字，只给每个设计点配一个有意义的断言：

| 覆盖面 | 主要测试类 | 说明 |
|---|---|---|
| Flowable **真引擎**集成 | `TicketFlowTest`、`TicketTaskFlowTest`、`TicketFlowListenerTest`、`TicketFlowListenerEventPublishTest`、`TicketFlowDefinitionInitializerTest` | 真 Flowable 8.0 引擎跑在 H2 上：发起流程 → 分派 → 接单 → 处理完成 → 验收 / 驳回 / 退回重分派 → 关闭；重复事件幂等；首笔 `TASK_CREATED` 早于 `processInstanceId` 回写用 businessKey 兜底；驳回后重新分派覆盖旧处理人；流程定义按租户幂等部署 |
| 工单 CRUD / 状态 / 并发 | `TicketServiceTest`、`TicketCreateRetryTest`、`TicketMapperTest`、`TicketControllerTest`、`TicketTaskControllerTest`、`TicketPageTest` | 工单号递增、并发撞 `uk_ticket_no` 时重新取号重试（最多 3 次）且流程只启动一次、创建时忽略 `assigneeId`、SLA 截止时间计算、CAS 0 行区分「不存在」与「状态已变更」、枚举校验、`@Idempotent` 注解契约、审计字段填充、延迟关联分页 SQL |
| SLA | `SlaServiceTest`（30 用例）、`SlaScanJobTest`、`SlaNotifierImplTest`、`SlaNotifyDispatcherTest`、`SlaNotifiedMarkerRedisImplTest`、`SlaRuleControllerTest`、`SlaRuleMapperTest`、`SlaCacheEvictTest` | 超时 / 预警判定、待验收与已关闭排除、按规则 warn 精确窗口、游标分批、CAS 防重、通知对象（处理人 + 部门负责人 / 未分派提交人 + 部门负责人 / 同一人去重）、`@Lock4j` key 含级别、Redis 已通知标记 SETNX + TTL、规则 CRUD 唯一性 + 删除后重建 |
| 搜索开关 + db / es 两路径 | `TicketSearchServiceTest`、`TicketSearchModeSwitchTest`、`TicketSearchServiceEsImplTest`、`TicketEsQueryBuilderTest`、`TicketSearchIndexServiceTest`、`TicketSearchControllerTest`、`TicketEsSyncJobTest` | db 实现 LIKE 嵌套 OR；默认 / db / es 可达 / es 不可达 fail fast / 非法值 / 大小写敏感；ES DSL 租户 + 数据权限过滤；索引 upsert / delete / syncAll；开关装配用 `ApplicationContextRunner` |
| MQ 开关（local / redis / rabbitmq） | `TicketMqModeSwitchTest`、`TicketEventPublisherTest`、`TicketEventProcessorTest`、`TicketEventWiringTest`、`TicketEventPublishTest`、`RabbitAutoConfigurationLocalModeTest` | 三种发布器 mock 校验（Stream key / exchange / routing key）、事务提交后发送、消费端按 ticketId 重读库 + 通知 + 索引、event 类型短路、非法值 fail fast、rabbitmq 不可达 fail fast、local 模式不连 RabbitMQ |
| 通知 | `TicketNotifyServiceTest`、`TicketNotifyTemplateSqlTest` | 4 个模板参数与代码实际传参逐个比对（契约测试）；退回接收人规则；失败吞异常 |
| 数据权限 H2 集成 | `TicketDataPermissionIntegrationTest`（16 用例，真 `DataPermissionInterceptor` + AOP）、`ItsmTicketDataPermissionRuleTest`（18 用例） | `all` / `self`（reporter OR assignee）/ 部门 / 多角色并集 / 无权限 `null = null`；无登录用户不拼条件；`loginUser.id == null` 时 `isVisible` 不授予「我的」可见性；`getTicket` 缓存命中路径 Java 侧 `isVisible`；报表 `enable=false`；ES DSL 里的 scope |
| 缓存 | `TicketCacheTest`（28 用例）、`TicketCacheLoaderTest`、`TicketCacheStoreRedisImplTest`、`TicketCacheWiringTest`、`TicketCacheWiringSmokeTest` | 命中 / miss 回填 / 空值标记防穿透 / 租户隔离（key 带 tenantId、跨租户不命中、无租户不缓存）/ 写时 afterCommit 失效 / 锁回源 double-check / 基础设施异常降级 DB |
| 报表 | `TicketReportServiceTest`、`TicketReportControllerTest` | 5 个指标口径（状态固定 5 行、未分类分组、分类已删除 / 跨租户不拼名、SLA 达成率分母 0、平均时长、处理人 Top10）、Excel 导出列 |

**未做**：真实 MySQL / Redis / ES / RabbitMQ 的端到端集成测试（见下节）；压测（设计文档 §6.11 的简化版 M4 可选，本轮**未做**，没有 QPS / P95 数字）。

---

## 已知限制 / 没做的事

**未验证 / 未做（诚实清单）**

1. **`docker compose up` 未实际执行**：编写文档的机器 Docker Desktop 未运行；`docker compose config` 校验通过（v5.5.1），但镜像构建、三个 SQL 在 `mysql:8.0` 容器 initdb 的顺序执行、server 容器连 `mysql:3306` / `redis:6379` 的端到端启动**没有跑过**。SQL 本身在真实 MySQL 8.4.4 上验证过：`ruoyi-vue-pro.sql → quartz.sql → itsm.sql` 全新库导入成功、重复执行两遍幂等（行数不变）、6 张表 + 索引 + 生成列唯一约束 + 7 个权限字符串 + 11 条菜单 + 11 条 role_menu + 4 个模板 + 2 个定时任务都在；`INSERT` / 逻辑删除后重建 SLA 规则 / 报表 6 条 SQL（`ONLY_FULL_GROUP_BY` 开启）都在真库上跑过。**没有在 MySQL 8.0 上跑过**（只有 8.4.4；用到的语法——`IF NOT EXISTS`、虚拟生成列 + 索引、`INSERT ... SELECT ... FROM DUAL WHERE NOT EXISTS`——8.0 全系列支持，但这是推断）。
2. **页面 / curl 流程没有对真实运行的服务跑过**：本机 Redis 未启动、Docker 未运行，没能起 `yudao-server`；README / API 文档里的 curl 是照 Controller / VO 源码写的，接口契约由 Controller 单测 + Flowable H2 集成测试覆盖，但「真实启动 → 登录 → 建单 → 走完流程 → 收到站内信 → 定时任务真的被 Quartz 触发」这条链路**没有实际观测过**。
3. **ES 与 RabbitMQ 分支未经真实容器联调**：只有代码 + mock 单测（见[可开关的通道](#可开关的通道)）；`elasticsearch` 模式在真实 ES + IK 上的分词 / 高亮 / 相关度排序、`rabbitmq` 模式在真实 broker 上的收发与重投都没有验证。不进简历数字。
4. **没有前端**：基座管理端 `yudao-ui-admin-vue3` 未包含；只做 `/admin-api` 接口。`sql/mysql/itsm.sql` 里的菜单 `component`（`itsm/ticket/index` 等）是按芋道命名习惯预填的占位，不影响后端接口；`/system/auth/get-permission-info` 能返回菜单树，但没有对应前端页面。
5. **未做压测**：设计文档 §6.11 的简化版（脚本打列表 / 搜索接口记录 QPS、P95）本轮未做，README 没有性能表。
6. **`itsm_ticket_category` / `itsm_ticket_comment` / `itsm_ticket_attachment` / `itsm_ticket_flow_log` 只有表，没有接口 / Service**：6 张表都在 DDL 里（字段与 H2 测试建表脚本一致），但只有 `itsm_ticket`、`itsm_sla_rule` 有 DO / Mapper；分类维护、评论、附件、流转日志的 CRUD 均未实现（分类名在报表里通过 `LEFT JOIN itsm_ticket_category` 拼接，需要手工 INSERT 分类；SLA 规则直接用 `categoryId`）。
7. **没有用 `@RateLimiter`**：设计文档 §6.8.3 提的「创建工单等高价接口标一个」本轮只做了 `@Idempotent`（5 秒同用户去重），没有加限流注解（`@RateLimiter` 是可选建议，不是硬要求）。
8. **没有 SSE 实时推送**：设计文档 §6.6 写的是「M2 不做实时推送，站内信落库为主；时间允许再调 `SseSenderApi`」——未接入，通知只在站内信里。
9. **`assignTicket` 的 `assigneeId` 不校验租户归属**：只校验 `AdminUserApi.getUser(assigneeId)` 存在且启用，没校验该用户是否属于当前租户（基座 `AdminUserApi` 是跨租户查询）。单租户使用没问题；多租户开放给外部管理员时需要补。
10. **报表是 tenant-wide、`getTicket` 的可见性校验在 Java 层**：报表不按工单三级可见范围过滤（决策 7）；`getTicket` 走缓存 / 不带数据权限的 SQL，可见性由 `ItsmTicketDataPermissionRule#isVisible` 在 Java 侧补齐（`isVisible` 与 SQL 分支同样防御 `loginUser.id == null`；`rule` 软依赖缺失时 fail-open，仅测试切片会没有该 Bean）。
11. **深分页只支持 `status` / `priority` 过滤**：带 `keyword` 或 `createTime` 时退回普通分页；`offset > 1000` 才触发延迟关联（阈值可配 `yudao.itsm.ticket.deep-page-offset-threshold`）。
12. **`ticketNo` 生成不是原子的（并发冲突有重试兜底）**：取当日最大号 + 1；并发创建撞 `uk_ticket_no` 时会重新取号并重试插入最多 3 次（含首次），仍失败则抛 `DuplicateKeyException` 回滚事务（不会重号）。重试在插入语句级别完成，Flowable 流程只在插入成功后启动一次。**`createTicket` 的事务隔离级别显式设为 `READ_COMMITTED`**：MySQL 默认的 `REPEATABLE_READ` 下事务读视图在首次一致性读时固定，重试的普通 SELECT 看不到并发事务刚提交的号，重试会空转，因此必须降级；`TicketCreateRetryTest` 有一条注解契约测试钉住这个隔离级别。后续如需彻底消除冲突可换 Redis INCR 或序列表。
13. **`infra_job` 插入不会自动进 Quartz**：`itsm.sql` 插了任务配置，但 Quartz 调度计划（`QRTZ_*`）不会凭空出现——部署后必须调一次 `POST /admin-api/infra/job/sync`（或管理端编辑保存一次）。`ticketEsSyncJob` 默认 `status = 2 STOP`（db 模式没有该 Bean）。
14. **其它租户看不到 ITSM 菜单**：只授权了租户 1 的 `super_admin`；租户 121/122/166 等用套餐 111/114，需要把 `26000..26016` 加进 `system_tenant_package.menu_ids`。
15. **`local` profile 的 `mock-enable=true` / 验证码关闭只适合本地**；`docker-compose.yml` 里 server 默认还是 `local` profile，生产部署要改 `--yudao.security.mock-enable=false` 等。
16. **没有在容器里验证的 Dockerfile 细节**：`yudao-server/Dockerfile` 是基座原样（`eclipse-temurin:17-jre`，`COPY ./target/yudao-server.jar`），需先 `mvn -pl yudao-server -am clean package -DskipTests`；JDK 17 下打包产出的 jar 名字由 `finalName` 决定（`yudao-server.jar`）。
17. **仓库历史里有 18 个已跟踪的 `.flattened-pom.xml`**：基座初始化提交带进来的（`.gitignore` 后来才加），后续提交不会再新增；未删除历史文件以免改动基座提交。
18. **SLA 通知 / 缓存 / 锁在真实 Redis 上的行为未验证**：`SlaNotifiedMarkerRedisImpl`、`@Lock4j`、`TicketCacheStoreRedisImpl` 只有 mock / 内存实现单测；`@Lock4j` 的真实 lock4j-redisson 行为、Redis 不可用时的降级路径在真 Redis 上未跑过（降级逻辑有单测覆盖）。

**已知的轻微不一致（记录备查）**

- `sql/mysql/itsm.sql` 里的通知模板 `WHERE NOT EXISTS` 比 `itsm_notify_template.sql` 多一个 `AND deleted = b'0'`（避免模板被逻辑删除后重跑脚本跳过）；模块资源文件 `yudao-module-itsm/src/main/resources/sql/itsm_notify_template.sql` 保留不动（`TicketNotifyTemplateSqlTest` 读的是它）。
- `TicketNotifyServiceImpl` 用 `sendSingleNotifyToAdmin` 而不是设计文档写的 `sendSingleNotify(userId, userType, ...)`（语义等价，少传 userType）。
- `TicketFlowDefinitionInitializer.DEPLOY_USER_ID = 1L` 写死部署人 / 模型管理员为 admin（用户 1）。若租户里没有 id=1 的管理员，部署会失败并 warn 跳过（不阻断启动）。
- `TicketFlowListener` 的流程定义 key 白名单只投影 `itsm_ticket_flow`。

---

## 目录结构

```
itsm/
├── pom.xml                          # 父 POM（基座原样 + 加 <module>yudao-module-itsm</module>）
├── docker-compose.yml               # MySQL 8 + Redis 7 + yudao-server（自研交付）
├── README.md                        # 本文件
├── docs/
│   ├── itsm-api.md                  # 接口清单（18 个接口 / 7 个权限 / 状态机）
│   └── superpowers/
│       ├── specs/2026-12-26-itsm-design.md      # 设计文档
│       └── plans/2026-12-26-itsm-implementation.md
├── sql/mysql/
│   ├── ruoyi-vue-pro.sql            # 基座表 + 种子数据（3.2MB，未改动）
│   ├── quartz.sql                   # QRTZ_* 表（基座原样）
│   └── itsm.sql                     # ★ 自研：6 表 + 4 模板 + 11 菜单 + 11 授权 + 2 定时任务（幂等）
├── yudao-dependencies/              # 基座原样
├── yudao-framework/                 # 基座原样（0 改动）
├── yudao-module-system/             # 基座原样（0 改动）
├── yudao-module-infra/              # 基座原样（0 改动）
├── yudao-module-bpm/                # 基座原样（0 改动）
├── yudao-server/                    # 基座（pom 加 itsm 依赖；Dockerfile 原样）
└── yudao-module-itsm/               # ★ 自研模块（79 主类 / 43 测试类 / 403 用例）
    ├── pom.xml
    └── src/
        ├── main/java/cn/iocoder/yudao/module/itsm/
        │   ├── controller/admin/
        │   │   ├── ticket/          # TicketController / TicketTaskController / TicketSearchController / TicketReportController + vo/
        │   │   └── sla/             # SlaRuleController + vo/
        │   ├── convert/ticket/      # TicketConvert（DO ↔ VO）
        │   ├── dal/
        │   │   ├── dataobject/      # TicketDO / SlaRuleDO（TenantBaseDO）
        │   │   ├── es/              # TicketEsDO / TicketEsMapper（Easy-ES，可选）
        │   │   └── mysql/           # TicketMapper（CAS / 延迟关联 / 报表 SQL）/ SlaRuleMapper / dto/
        │   ├── enums/               # TicketStatusEnum / TicketPriorityEnum / SlaStatusEnum / TicketEventTypeEnum / TicketSearchModeEnum / TicketMqModeEnum / TicketNotifyTemplateEnum / ErrorCodeConstants ...
        │   ├── framework/
        │   │   ├── datapermission/  # ItsmTicketDataPermissionRule（三级可见范围）
        │   │   └── flowable/        # TicketFlowListener（状态投影）
        │   ├── job/                 # SlaScanJob / TicketEsSyncJob（Quartz JobHandler）
        │   ├── mq/                  # TicketEvent / 三种 Publisher + 三种 Listener / TicketEventProcessor / 两个 ModeValidator
        │   └── service/
        │       ├── ticket/          # TicketService / TicketFlowService / TicketFlowDefinitionInitializer / cache/（TicketCacheService / Loader / Store）
        │       ├── sla/             # SlaService / SlaNotifier / SlaNotifyDispatcher / SlaNotifiedMarker
        │       ├── search/          # TicketSearchService + Db/Es Impl / TicketEsQueryBuilder / TicketSearchIndexService / TenantSearchGuard / TicketSearchModeValidator
        │       ├── notify/          # TicketNotifyService
        │       └── report/          # TicketReportService
        ├── main/resources/
        │   ├── bpmn/itsm_ticket_flow.bpmn20.xml     # 流程定义（启动时按租户部署）
        │   └── sql/itsm_notify_template.sql         # 4 个模板（已并入 sql/mysql/itsm.sql；此文件供契约测试读取）
        └── test/
            ├── java/...                              # 43 个测试类 / 403 用例
            └── resources/
                ├── application-unit-test.yaml
                └── sql/                              # H2 建表（含 flowable/ LEGACY 版）
```

---

## 参考

- 芋道源码 `ruoyi-vue-pro` `master-jdk17`（MIT）：<https://github.com/YunaiV/ruoyi-vue-pro>
- 设计文档：`docs/superpowers/specs/2026-12-26-itsm-design.md`
- 接口文档：`docs/itsm-api.md`
