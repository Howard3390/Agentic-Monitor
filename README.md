# Agentic Monitor Java 版

本地可运行的 Java 智能运维诊断平台：用户通过中文提问，模型只选择只读工具，**由 Java 服务端**校验资产与技能前置条件、采集实测观测值，并通过 SSE 实时展示执行进度与基于实测数据的诊断报告。

- 技术栈（v2，AgentScope 迁移版）：JDK 21、Maven Wrapper、Spring Boot 3.5.16、**AgentScope Java 2.0.1**（`io.agentscope:agentscope-core` + `io.agentscope:agentscope-extensions-model-openai`，由 `ReActAgent` 驱动多轮决策、`Toolkit` 分发诊断工具）、Spring MVC、Bean Validation、Jackson、Spring JDBC、JUnit 5、SNMP4J 3.13.2、SSHJ 0.50.0、H2 / MySQL Connector/J；前端 Vue 3 + Vite。
- 行为基线来自旧 Python 项目（只读参考目录 `../agentic-zabbix-public`），新项目完全独立：未复制真实 `.env`、`inventory.json`、`.data/`、密钥、虚拟环境或 `.git`；技能正文、脱敏资产示例与配置模板已复制到本项目。
- 任务书 v1 的 Spring AI 1.1.8 版本（78 个测试的历史基准）已被本版替换为 AgentScope Java 2.0.1；当前代码中不再包含 Spring AI 依赖。
- 两种运行模式：**demo**（默认，离线、模拟数据、不连接外网/真实主机/模型）与 **live**（真实模型 + 三种真实只读探针 + 独立应用 MySQL）。两者共用同一套 Agent 循环、工具校验、任务管理、SSE、持久化与展示逻辑。

![初始页面](docs/screenshots/01-initial.png)

## 主要能力

- **受控工具调用**：只注册六个固定工具 `list_assets`、`load_skill`、`check_snmp`、`check_docker`、`check_mysql`、`observation_history`；参数只允许 Schema 定义的字段，类型不符、额外字段、未知工具、未知资产都会被拒绝并返回可纠正错误。
- **Java 控制的 Agent 循环**：每轮开始前对已加载技能取快照，快照同时控制模型可见工具与服务端执行权限；若同一轮同时收到 `load_skill` 与 `check_mysql`，前者成功、后者被拒绝并提示「下一轮再调用」。每个新问题重新从空技能集合与 6 轮预算开始；禁止按用户输入拼接技能路径。
- **AgentScope 驱动多轮决策**：`TaskController → TaskService → DiagnosticAgent.run → ReActAgent → Toolkit → ToolExecutor → ProbeService`。每个问题创建一个独立的 `ReActAgent`（独立上下文、技能集合与轮次预算）并只发起一次 Agent 调用；六个业务工具以 `AgentTool` 适配器注册到 `Toolkit`，按模型返回顺序串行（`parallel=false`）调用，结果作为 `ToolResultBlock` 按原 `tool_call_id` 回填。`ReActAgent` 设为 `maxIters=6`、`maxRetries=1`；通过 `ModelInvoker` 提供的 `onModelCall` 中间件完成单轮超时（取配置上限与任务剩余时间较小值）、模型并发上限（信号量）、每轮技能快照过滤可见工具、轮次与 Token 统计，并拦截 `ReActAgent` 达到上限后的自动总结模型请求，避免额外模型调用；预算耗尽统一以 `max_rounds_exceeded` 终止。
- **会话与任务**：每会话同时只运行一个任务（重复提交 409 `session_busy`）；状态 `QUEUED → RUNNING → SUCCESS / FAILED / TIMEOUT / CANCELLED`，终态只写入一次；有界线程池/队列（满则 429 `queue_full`）、按资产并发与每资产每分钟频率限制、任务总超时与幂等取消。
- **实时进度**：Spring MVC `SseEmitter` 推送 `task.started / skill.loaded / tool.started / tool.completed / tool.failed / task.finished`，事件包含 `taskId`、递增 `seq`、UTC 时间、公开摘要与结构化细节；保留每任务有限事件记录（默认 500 条），支持先完成后订阅回放与 SSE 断线重连。
- **观测与审计**：`monitor_task`、`monitor_tool_call`、`monitor_observation` 三张表；同一任务同一 `callId` 唯一，重复调用复用结果而不重复执行/记录；每资产保留最近 20 条观测，历史工具取最近 5 条（`historical=true`）；应用重启把遗留 `QUEUED/RUNNING` 标记为 `FAILED(app_restart)`。
- **容量展示**：内部保留 `*_gib` 数值，对外转换为 `*_size` 十进制 MB/GB 文本（达到 1000 MB 改用 GB、不使用科学计数法、不修改原记录）。
- **安全**：资产列表不暴露环境变量名与凭据；连接参数只在探针内部解析；日志、模型上下文、数据库、SSE、HTTP 返回过滤密码、community、API Key 与原始异常（模型/驱动/SSH 异常只返回安全错误码与状态码/类型）。

## 环境要求

- JDK 21（本机验证版本 Temurin 21.0.13.1；需设置 `JAVA_HOME`）
- Node.js 20+ 与 npm（本机验证 Node 24.21 / npm 11.19）
- Maven 无需单独安装：项目自带 `mvnw` / `mvnw.cmd`（Maven Wrapper 3.3.4，自动下载 Maven 3.9.16）

> 本机环境说明：机器原本未安装 JDK/Maven，已下载 Temurin JDK 21 到 `C:\Users\testh\.jdks\jdk-21.0.13.1+2`，Maven 到 `C:\Users\testh\.maven\apache-maven-3.9.16`，并在用户级设置了 `JAVA_HOME`（新开的终端生效）。

## 快速开始（干净目录，demo 离线演示）

在项目根目录（PowerShell）依次执行：

```powershell
# 1. 前端依赖（已有 node_modules 且前端未改动可跳过 npm ci）与生产构建（产物在 frontend/dist）
npm --prefix frontend ci
npm --prefix frontend run build

# 2. 启动 demo（绑定 127.0.0.1:8082；前端构建产物会被打进静态资源，直接打开 8082 即可）
#    -DskipTests 只跳过测试执行；Maven 仍会编译主代码与测试代码（快速验收命令）
.\mvnw.cmd "-DskipTests" spring-boot:run "-Dspring-boot.run.profiles=demo"

# 可选：运行全部自动化测试（surefire 同时运行 *Test 与 *IT；完整构建见文末验证记录）
.\mvnw.cmd clean verify
```

打开 <http://127.0.0.1:8082/>。页面顶部会标注「演示模式 · 模拟数据（不连接外网、真实主机或模型）」。

- demo 使用 H2 文件库 `./.data/demo-monitor.mv.db`（自动建表；删除 `.data/` 可重置）。演示资产为 `example-linux`、`example-fallback`、`example-slow`（全部为模拟数据）。
- 若未先执行前端构建，后端只提供 API；页面请用下方开发服务器访问。

前端开发模式（端口 5174，`/api` 代理到 `http://127.0.0.1:8082`）：

```powershell
# 终端 A：启动后端
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=demo"

# 终端 B：启动前端开发服务器
npm --prefix frontend run dev
```

打开 <http://127.0.0.1:5174/>。代理目标可用环境变量 `VITE_API_PROXY_TARGET` 覆盖（默认 `http://127.0.0.1:8082`）。

请求示例（与任务书一致，已用 Windows PowerShell 实测）：

```powershell
$task = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8082/api/tasks' -ContentType 'application/json; charset=utf-8' -Body '{"question":"检查示例主机的 MySQL 连接情况"}'
Invoke-RestMethod -Uri "http://127.0.0.1:8082/api/tasks/$($task.taskId)"
```

> 提交后立即查询可能仍是 `QUEUED`/`RUNNING`（demo 中约 0.7–3 秒完成）；稍后再次查询或打开页面即可看到最终回答、事件摘要、统计与观测引用。

## demo 演示场景与预期值

可在页面左侧选择资产后直接点击欢迎页的建议问题，或手动输入：

| 场景 | 选择资产 / 问题 | 预期结果（全部为模拟数据） |
|---|---|---|
| **MySQL 连接占用率较高** | `example-linux`：「检查示例主机的 MySQL 连接情况」 | 事件：`load_skill(mysql-diagnosis)` → `check_mysql`；3 轮模型调用、2 次工具调用；版本 8.0.36，当前连接 142 / 最大连接 151，**连接占用率 94.04%**，缓冲池数据 536.9 MB，命中率 99.99%；业务库 2、表 4、视图 1；判断「连接占用率较高…」；观测面板 MySQL 卡片同步刷新。 |
| **Linux 分区回退** | `example-fallback`：「检查示例主机 example-fallback 的分区情况」 | `check_snmp`；dskTable 为空回退 hrStorage：`/` 剩余 **805.3 MB**（0.75 GiB）、已用 25%、**inode 使用率不可用**、warning「dskTable 未配置，分区来自 HOST-RESOURCES-MIB；inode 使用率不可用」；CPU 使用率 5%、可用内存 3.22 GB。该资产未配置 docker/mysql，检查这些服务会被拒绝且不会发起连接。 |
| **Docker 探针超时** | `example-slow`：「检查 example-slow 的 Docker 容器」 | 事件：`tool.started` → `tool.failed`（`probe_timeout`，`docker check failed: timeout`）；回答明确「采集失败…不能据此判断主机宕机」；观测保存 `ok=false, error_code=probe_timeout`。 |
| **可取消的演示任务** | `example-slow`：「对 example-slow 做全面综合检查（可取消演示）」 | 计划 6 轮（加载 snmp 技能→SNMP→Docker 超时→加载 mysql 技能→MySQL→最终回答），每次慢速探针约 2.5 秒。执行中点击「取消任务」（或 `POST /api/tasks/{id}/cancel`）：状态立即稳定为 `CANCELLED`，不再追加事件、不写入观测、迟到结果不覆盖终态、释放会话与探针配额；同一会话可继续发起并完成新任务。 |
| **综合巡检（不取消）** | `example-slow`：同上，等其完成 | `SUCCESS`，6 轮模型调用、5 次工具调用（两个 `load_skill` + 三次检查），回答包含 SNMP、Docker（失败但保留警告/错误）与 MySQL 三个章节。 |
| **资产清单 / 历史对比** | 任意资产：「目前监控了哪些资产？」 / `example-fallback`：「查看 example-fallback 的历史观测」 | `list_assets` 返回脱敏清单（不含环境变量名）；`observation_history` 返回最近 5 条已保存观测，带 `historical=true`，仅用于对比、不替代当前查询；历史工具不发起新采集。 |
| **新建对话 / 会话互斥** | 左侧「开始新对话」 | 清空页面消息与上下文；下一个任务由服务端生成新的 `sessionId`。同一 `sessionId` 同时只允许一个任务，重复提交返回 409 `session_busy` 并带活动任务 `taskId`。 |
| **直接只读探测** | 右侧观测面板「立即只读探测：SNMP / Docker / MySQL」或 `POST /api/assets/{asset}/probes/{kind}` | 不调用 LLM；复用资产校验、限流、每资产并发、超时与观测审计（观测 `source=DIRECT`）。如对 `example-fallback` 探测 MySQL → 400 `service_not_configured`；连续超频 → 429 `rate_limited`。 |

页面效果：

![MySQL 诊断完成](docs/screenshots/02-mysql-diagnosis.png)

![执行中时间线](docs/screenshots/03-running-timeline.png)

![取消后的稳定终态](docs/screenshots/04-cancelled.png)

### 一次实际任务说明（AgentScope 执行路径、技能校验、超时取消与资源释放）

以下为 demo 中「检查示例主机的 MySQL 连接情况」的真实运行轨迹（PowerShell 快速验收与页面实测一致）：

1. `POST /api/tasks` 返回 202 `{taskId, sessionId, status:"QUEUED"}`；有界线程池拒绝超限请求（429 `queue_full`），会话互斥（409 `session_busy`）。
2. 工作线程 `markRunning` → 发布 `task.started`（seq=1）；`DiagnosticAgent.run` 新建独立的 `Toolkit`（`parallel=false`）、`AgentTaskState`、`ModelInvoker` 任务中间件与 `ReActAgent`（`maxIters=6`、`maxRetries=1`），从 `SessionStore` 取有界历史转换成 AgentScope `Msg`，与当前问题各注入一次，只调用一次 `agent.call(msgs, runtimeContext).block()`。
3. **第 1 轮**：中间件冻结本轮技能快照（空）并过滤传给模型的工具列表——不包含 `check_mysql` 与 `check_snmp` → 脚本化（live 为真实）模型经适配器返回 `load_skill({"name":"mysql-diagnosis"})` → `Toolkit` 路由到 `ToolSpecAgentTool` → `ToolExecutor` 校验参数与根名单并读取内置文档 → 发布 `skill.loaded`、`tool.completed`；`AgentTaskState` 将技能记入**下一轮**可用集合；`ToolResultBlock` 按原 `tool_call_id` 回填给 ReActAgent。
4. **第 2 轮**：`ReActAgent` 推进到下一轮推理，中间件重新冻结快照（含 `mysql-diagnosis`）→ 模型可见 `check_mysql` → 返回 `check_mysql({"asset":"example-linux"})` → `Toolkit` 调用同一执行器 → 校验技能快照、参数、资产（清单名称或唯一 IP）、服务配置、限流/并发闸门 → 执行探针 → 观测入库（每资产保留最近 20 条）→ 结果转换为 `*_size` 文本按原 `tool_call_id` 回填 → `tool.completed`。
5. **第 3 轮**：模型返回最终回答（无工具调用）→ `ReActAgent` 结束循环返回 `Msg` → `DiagnosticAgent` 提取文本、替换 `display_name`、归一化二进制容量文本 → 任务服务写入唯一终态并发布 `task.finished(SUCCESS)`，任务/工具调用/观测记录均已落库，SSE 关闭；会话仅保留有界问答上下文（默认最近 6 轮、12000 字符），**技能授权与本次实时观测不跨问题保留**。

同轮 `load_skill` + `check_mysql` 场景：本轮快照在本轮模型调用前已冻结（不含 MySQL 技能），`load_skill` 执行成功并记入下一轮集合，而紧随其后的 `check_mysql` 用同一份快照校验被拒绝并返回「请先调用 load_skill 读取 mysql-diagnosis，下一轮再调用 check_mysql」；下一轮快照才包含该技能。同一任务内重复 `callId`：AgentScope 自身按调用标识收敛同轮重复调用，服务端执行器仍以 `cachedOutcome` 复用已记录结果，不重复执行探针、不重复记录与推送事件。模型返回缺少 `id`/`name` 的工具调用时，模型输出协议校验装饰器（`ModelInvoker.wrapModel`）与中间件立即以 `invalid_model_protocol` 终止，不会静默丢弃后继续请求模型。

超时与取消（实测覆盖）：任务总超时（默认 120s，测试中配置为 600ms）或取消请求在同一把锁内原子写入唯一终态并发布 `task.finished`，随后中断工作线程。`ProbeService` 在等待探针结果时分片检查取消标记并周期性检查任务剩余时间，取消/超时后尽快取消探针 Future 并释放每资产并发许可；被取消/超时的探针不写入观测、不再追加事件；后续模型与探针调用在中间件/执行器检查点终止；迟到的探针或模型结果因终态已写入而被丢弃（测试等待超过慢速探针时长后确认状态、事件数、观测均不变）。应用重启后遗留的 `QUEUED/RUNNING` 任务被标记为 `FAILED(app_restart)`。

## live 模式（真实模型与探针）

1. 复制配置模板并填写自己的值（两者均已被 `.gitignore` 排除）：

```powershell
Copy-Item .env.example .env
Copy-Item inventory.example.json inventory.json
```

2. `.env` 配置项：

| 变量 | 说明 |
|---|---|
| `MODEL_API_KEY` / `MODEL_BASE_URL` / `MODEL_NAME` | OpenAI Chat Completions 兼容、支持 tool calling 的模型（经 AgentScope `OpenAIChatModel` 非流式调用）。`MODEL_BASE_URL` **必须** `https://` 开头；`OpenAiModelClient.resolveEndpoint` 兼容仅域名（自动补 `/v1/chat/completions`）、带前缀的版本路径（如 `/api/v1`）、以及完整的 `/v1/chat/completions` 或 `/api/chat/completions` 接口路径，避免重复拼接或漏拼 `/v1`。 |
| `APP_DB_URL` / `APP_DB_USER` / `APP_DB_PASSWORD` | **独立的应用 MySQL**，保存任务、工具调用记录与观测审计；应用写入账号与被监控 MySQL 的只读账号严格隔离。不要与 `MONITOR_MYSQL_*` 共用账号或库。 |
| `LINUX_SNMP_COMMUNITY` | 被监控主机的只读 SNMP community。 |
| `MONITOR_SSH_HOST` / `MONITOR_SSH_PORT` / `MONITOR_SSH_USER` / `MONITOR_SSH_PASSWORD` | Docker 检查（SSH）；`MONITOR_SSH_HOST` 必须等于清单中该资产的 `host`。目标主机密钥需预先存在运行用户的 `~/.ssh/known_hosts`，未知或变更的密钥会被拒绝。 |
| `MONITOR_MYSQL_HOST` / `MONITOR_MYSQL_PORT` / `MONITOR_MYSQL_USER` / `MONITOR_MYSQL_PASSWORD` | MySQL 检查（直连）；`MONITOR_MYSQL_HOST` 必须等于清单中该资产的 `host`。使用由 DBA 人工创建的只读监控账号（只授予查询实例状态与 `information_schema` 的权限）。 |

3. `inventory.json`：沿用 `inventory.example.json` 结构（`assets` 非空对象；`kind` 仅 `snmp_v2c`；可选 `profile: linux_host`；普通模式 `checks` 为 1–20 个命名数值 OID；`services` 仅 `docker`/`mysql`，各含 `host_env/port_env/user_env/password_env` 四个环境变量名）。把 `host` 改成你有权监控的实际主机。

4. 初始化应用库：首次以 live 启动时，Spring SQL 初始化自动执行 `src/main/resources/db/schema-mysql.sql`（全部为幂等的 `CREATE TABLE IF NOT EXISTS`）；也可以由 DBA 手工执行该脚本：

```sql
CREATE DATABASE IF NOT EXISTS agentic_monitor DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
-- 然后执行 src/main/resources/db/schema-mysql.sql
```

5. 启动：

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=live"
```

缺少必要配置或 `MODEL_BASE_URL` 非 HTTPS 时，启动立即失败并明确列出缺失的变量名（例如「live 模式缺少必要配置：MODEL_API_KEY, APP_DB_URL…；不会回退到模拟数据」），**不会静默返回模拟数据**。

### 配置加载方式与优先级

- Spring Boot 常规加载 `application.yml`，再按激活配置档叠加 `application-demo.yml` 或 `application-live.yml`；未指定 profile 时默认 `demo`（安全离线默认）。
- `DotEnvEnvironmentPostProcessor`（注册于 `META-INF/spring.factories`）在 Spring 完成配置数据加载后读取项目根目录 `.env`（可用 `APP_ENV_FILE` 指定其他文件），并作为属性源插入到系统环境变量之后、配置文件之前。
- 因此优先级（高 → 低）为：**命令行参数 / Java 系统属性 / 操作系统环境变量 > `.env` > `application.yml` / `application-{profile}.yml` 默认值**。真实环境变量始终可以覆盖 `.env`，`.env` 也可以覆盖 yml 默认值。
- live 校验与探针都通过 Spring `Environment` 取值；`.env` 与系统环境变量均可用。探针连接参数只在探针内部解析；日志、模型上下文、数据库、SSE、HTTP 返回均不包含凭据；模型/驱动/SSH 异常只返回安全错误码与状态码或异常类型，不返回原始响应体/异常消息。
- 日志对 `io.agentscope` 保持 `INFO`（AgentScope 仅在 DEBUG 级别打印模型请求/响应体），避免在日志中输出提示词与对话内容。

### live 探针行为摘要

- **SNMP（SNMP4J，固定 OID）**：普通模式只查询清单定义的 1–20 个 OID，不支持 OID 报告 `unsupported_oids` 并保留部分结果；`linux_host` 使用 `LinuxHostReader` 计算 CPU 使用率（空闲率 99% → 使用率 1%）、总内存/空闲/可用内存（区分 `free` 与 `available`）、分区（先 dskTable，空则回退 hrStorage 并说明 inode 不可用）、忽略 `lo`、按两次约 1 秒采样的**实际耗时**计算网卡速率，计数器缺失或倒退时速率为空；单次请求超时 2 秒、重试 1 次，遍历行数限制 32/64/32；保留部分成功与 warnings。
- **Docker（SSHJ，固定命令）**：仅执行 `docker version --format '{{.Server.Version}}'`、`docker ps -a --format '{{json .}}'`、`docker stats --no-stream --format '{{json .}}'`；连接超时 8 秒、命令超时 20 秒、stdout/stderr 各限制 200000 字节；按容器名关联 stats；返回总数、运行数、最多 50 条明细与 `truncated`；严格校验 `~/.ssh/known_hosts`，未知/变更密钥拒绝（`host_key_rejected`）。
- **MySQL（JDBC，固定查询）**：连接超时 6 秒、读/写超时 8 秒；只执行固定的版本/状态/最大连接数/InnoDB 指标查询与 `information_schema` 目录查询（排除 `information_schema`、`mysql`、`performance_schema`、`sys`）；表与视图明细各最多 50 条并带截断标识，`estimated_rows` 注明为估算值；元数据权限不足时保留基础状态（`metadata_error`）；连接占用率与缓冲池命中率在分母为零或指标缺失时返回 `null`；不读取业务表内容，不接受自定义 SQL。

## 默认资源限制与配置（`application.yml`，前缀 `app.*`）

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `app.task-timeout` | `120s` | 任务总超时（含排队时间） |
| `app.model-round-timeout` | `60s` | 单轮模型调用超时 |
| `app.probe-timeout` | `30s` | 单次探针执行超时 |
| `app.limits.max-concurrent-tasks` | `4` | 同时运行的任务数（有界线程池大小） |
| `app.limits.queue-capacity` | `16` | 等待执行的任务队列长度；运行数 + 队列已满 → 429 `queue_full` |
| `app.limits.max-concurrent-probes` | `8` | 同时执行的探针数 |
| `app.limits.probe-queue-capacity` | `16` | 探针等待队列；满 → 结构化错误 `probe_busy` |
| `app.limits.per-asset-concurrency` | `1` | 单资产同时执行的探针数量；超出 → `asset_busy`（直接探测 429） |
| `app.limits.per-asset-requests-per-minute` | `20` | 单资产每分钟探针请求次数；超出 → `rate_limited`（直接探测 429） |
| `app.limits.max-concurrent-model-calls` | `8` | 模型调用线程上限；满 → `model_busy` |
| `app.session.max-exchanges` | `6` | 会话上下文保留的最近问答对数 |
| `app.session.max-context-chars` | `12000` | 会话上下文保留的字符上限 |
| `app.events.max-per-task` | `500` | 每任务保留的事件记录上限（完成后订阅时回放） |
| `server.address` / `server.port` | `127.0.0.1` / `8082` | 服务绑定地址与端口（若改端口，请同步调整 `frontend/vite.config.js` 的代理目标） |
| `app.demo.probe-delay-ms` / `slow-probe-delay-ms` / `model-delay-ms` / `snmp-sample-window-ms` | `350` / `2500` / `120` / `200` | 仅 demo 的模拟延迟（毫秒），用于让页面看到真实进度事件 |

## API 约定

错误统一返回 `{ "errorCode": "...", "message": "...", "taskId": "..."? }`；参数错误 400、未知资源 404、会话忙 409、超限 429。

| 方法与路径 | 说明 |
|---|---|
| `GET /api/assets` | 返回脱敏资产列表 `{assets:[{name, display_name, kind, host, description, services}]}`（不含环境变量名与凭据） |
| `GET /api/meta` | 运行模式、是否 demo、模型名、资产数、任务超时秒数（页面用于模式徽标） |
| `POST /api/tasks` | 请求 `{"question":"...", "sessionId":"可选"}`；202 返回 `{taskId, sessionId, status:"QUEUED"}`；同会话已有活动任务 → 409 `session_busy`；队列满 → 429 `queue_full` |
| `GET /api/tasks/{taskId}` | 返回状态、会话、问题、模型、是否 demo、最终回答、错误码/消息、统计（用时、轮数、工具调用次数、Token 用量与 `usageKnown`、模型耗时）、事件摘要 `events`、观测引用 `observations` |
| `GET /api/tasks/{taskId}/events` | SSE 事件流（`text/event-stream`）；事件名 `task.started / skill.loaded / tool.started / tool.completed / tool.failed / task.finished`；`data` 为 JSON（`taskId, seq, type, timestamp, summary, detail`）。运行中实时推送；已终态会回放已存事件后关闭；应用重启后从数据库快照合成 `task.finished` |
| `POST /api/tasks/{taskId}/cancel` | 幂等取消；排队中与执行中均可取消；重复调用或对已终态任务调用只返回当前状态视图；未知任务 404 |
| `GET /api/assets/{asset}/observations?kind=&limit=` | 已保存观测（按 `checked_at, id` 升序返回最近 `limit` 条，`limit` 最大 20 并被限制在 1–20）；`kind` 支持 `snmp`/`snmp_v2c`/`docker`/`mysql`；返回 `*_size` 展示文本，不修改存储记录 |
| `POST /api/assets/{asset}/probes/{kind}` | 显式单次只读探测，`kind` 限 `snmp`/`docker`/`mysql`；对应旧 `--probe`，不调用 LLM、不注册为模型工具；复用资产校验、限流、每资产并发、超时与观测审计（`source=DIRECT`）。`service_not_configured` 400、未知资产 404、限流/并发 429；探针本身失败（如超时）返回 200 + `ok=false` 与 `error_code` 并写入观测 |

SSE 示例（PowerShell `curl.exe`）：

```powershell
curl.exe -N "http://127.0.0.1:8082/api/tasks/<taskId>/events"
```

## 数据库表与设置

建表脚本：`src/main/resources/db/schema-h2.sql`（demo，H2 `MODE=MySQL`）与 `src/main/resources/db/schema-mysql.sql`（live 应用库 MySQL）；均为幂等脚本，Spring SQL 初始化在对应 profile 启动时自动执行（`spring.sql.init.mode=always`）。

- `monitor_task`：`id`、`session_id`、`question`、`status`、`created_at`、`started_at`、`finished_at`、`model`、`rounds`、`prompt_tokens`、`completion_tokens`、`total_tokens`、`usage_known`、`model_duration_ms`、`error_code`、`error_message`、`answer`、`observation_refs`。
- `monitor_tool_call`：`task_id`、`round`、`call_id`、`tool_name`、`asset`、`started_at`、`duration_ms`、`status`、`error_code`、`summary`，唯一约束 `(task_id, call_id)`。
- `monitor_observation`：`asset`、`kind`、`ok`、`checked_at`、`data`（完整结构化观测 JSON，保留内部数值）、`warnings`、`error_code`、`error_message`、`source`（`AGENT`/`DIRECT`）、`task_id`、`created_at`，索引 `(asset, checked_at)` 与 `(asset, kind, checked_at)`。

观测策略：每资产保留最近 20 次（写入与裁剪在同一资产锁 + 事务内完成，排序按 `(checked_at, id)`，并发写入顺序稳定）；历史工具取最后 5 次；页面按 `kind` 各取最新一条。失败的观测同样保留（`ok=false` + 安全 `error_code`/`error`）；模型判断只保存在任务 `answer` 中，不混入观测记录。Token 用量按任务累加各轮模型实际返回的输入/输出 Token 与耗时；任一轮缺失时 `usage_known=false`，页面显示「未知」。

## 项目结构

```text
agentic-monitor-java/
├── pom.xml / mvnw / mvnw.cmd / .mvn/wrapper/        Maven 与 Maven Wrapper
├── .env.example / inventory.example.json / .gitignore
├── frontend/                                        Vue 3 + Vite（开发端口 5174，/api 代理到 8082）
│   ├── package.json / package-lock.json / vite.config.js / index.html
│   └── src/  App.vue、api.js、markdown.js、styles.css、components/*.vue
├── docs/screenshots/                                页面实测截图
└── src/
    ├── main/java/com/agentic/monitor/
    │   ├── agent/       DiagnosticAgent（ReActAgent + Toolkit 适配）、AgentTaskState、ModelInvoker（onModelCall 中间件/协议校验）、ToolRegistry、ToolExecutor
    │   ├── api/         控制器、统一错误处理与 DTO
    │   ├── config/      AppProperties、Core/Demo/LiveConfiguration、DotEnvEnvironmentPostProcessor
    │   ├── demo/        DemoSnmpProbe、DemoDockerProbe、DemoMySqlProbe、固定夹具与 FixtureSnmpSession
    │   ├── inventory/   InventoryLoader、AssetRegistry（资产校验与唯一 IP 解析）
    │   ├── model/       ModelClient 接口、OpenAiModelClient（AgentScope OpenAIChatModel）、AgentScopeScriptedModel（适配为 AgentScope Model）、DemoModelClient、ScriptedDemoModel（脚本化假模型）
    │   ├── observation/ ObservationRepository 与 JDBC 实现
    │   ├── probe/       SnmpProbe/Snmp4jProbe、LinuxHostReader、DockerProbe/SshDockerProbe、MySqlProbe/JdbcMySqlProbe、ProbeService、ProbeGate
    │   ├── skill/       SkillRegistry（内置技能白名单加载）
    │   ├── task/        TaskService、TaskRuntime、SessionStore、TaskExecution、JDBC 仓储、启动恢复
    │   ├── units/       CapacityFormatter（等价于旧 units.py）
    │   └── util/        Times、Sanitizer
    ├── main/resources/
    │   ├── application.yml / application-demo.yml / application-live.yml
    │   ├── prompts/system-prompt.md                 系统提示（与旧版一致）
    │   ├── skills/snmp-diagnosis/SKILL.md、skills/mysql-diagnosis/SKILL.md（从旧项目复制）
    │   ├── demo/inventory-demo.json                 demo 模拟资产
    │   ├── db/schema-h2.sql、db/schema-mysql.sql    建表脚本
    │   └── META-INF/spring.factories                .env 环境后处理器注册
    └── test/java/com/agentic/monitor/               单元测试与集成测试（*Test / *IT）
```

## 测试

```powershell
.\mvnw.cmd clean verify
```

`surefire` 配置同时运行 `**/*Test.java` 与 `**/*IT.java`。迁移到 AgentScope 后当前共 **81 个测试，0 失败 / 0 错误**（最近一次 `mvnw.cmd clean verify` 运行结果，命令见文末）。旧版 Spring AI 1.1.8 的 78 项测试结果仅作为历史基准，不代表当前结果。

| 测试类 | 覆盖点（对应旧测试基线或 Java 新增能力） |
|---|---|
| `agent.AgentCoreTest`（18） | 在真实 AgentScope `ReActAgent` + `Toolkit` + 脚本化模型适配器上验证：先 `load_skill` 下一轮才能检查；同轮加载+检查仅执行加载并拒绝提示「下一轮再调用」；新问题重置授权；未知技能/路径穿越被拒（JSON Schema 枚举）；容量转换与回答归一化；list_assets 流程与 display_name 替换；六轮上限（拦截自动总结、不产生第 7 次模型请求）与第六轮成功；空回答/缺少调用标识/空回复的明确终止；未知工具/额外字段/类型不符由 Toolkit Schema 校验拒绝并可纠正，`ToolExecutor` 直接调用时仍保留语义校验（未知工具、额外字段、类型、非对象、非法 JSON、缺少参数、未知技能、技能前置）；重复 `callId` 只执行一次且只记录一次（含执行器缓存复用）；历史工具最近 5 条且 `historical=true`；失败探针结构化返回与 `tool.failed`；Token 用量累计与缺失标记；系统提示校验 |
| `inventory.InventoryTest`（6） | `test_basic`/`test_services` 迁移：示例清单解析；拒绝已移除的 `http` 类型；非法服务配置/端口/环境变量名/OID/未知 profile/未知服务被拒；唯一 IP 解析、重复 IP 要求资产名、未知资产拒绝；脱敏资产列表 |
| `probe.LinuxHostReaderTest`（6） | `test_snmp_host` 迁移：CPU 空闲 99%→使用率 1%、内存 GiB/百分比、dskTable 分区、网卡按实际耗时算速率；忽略 lo；hrStorage 回退（0.75 GiB、25%、inode 为 null、warning）；计数器缺失/倒退速率为空；部分成功与 warnings；超时与无指标明确失败 |
| `probe.SnmpProbeTest`（5） | 缺 community 不打开会话；linux_host 经固定 Reader；普通模式只查清单 OID；不支持 OID 部分失败；超时错误脱敏 community |
| `probe.DockerProbeTest`（6） | `_gib` 换算（1024 MiB→1.0、1GB→0.931）；容器与 stats 按名称关联；50 条明细截断而总数完整；三条固定命令与 8s/20s/200000 字节限制常量；非法 JSON 输出；服务连接解析（缺环境变量/host 不匹配/端口非法/未配置服务）且不泄露密码 |
| `probe.MySqlProbeTest`（6） | `_mysql_check`/`_mysql_catalog` 迁移：汇总值、无凭据泄露、固定查询顺序与参数；51 张表截断为 50 且总数/截断标识正确；元数据权限失败保留基础状态；分母为零/指标缺失返回 null；host 不匹配/缺项不打开连接；驱动异常映射为安全错误且关闭会话 |
| `observation.JdbcObservationRepositoryTest`（5） | 持久化往返；每资产最近 20 条裁剪与 `(checked_at,id)` 稳定顺序；并发写入无错且顺序确定；按 kind 取最新 + `*_size` 转换不修改原记录；失败观测保留错误与 warnings |
| `units.CapacityFormatterTest`（5） | `test_units` 迁移：MB/GB 切换与 1000 MB 阈值、无科学计数法、科学计数法/二进制文本归一化、空值、历史转换不修改原对象 |
| `config.LiveConfigurationTest`（5） | live 缺项快速失败并列出缺失项、非 HTTPS 被拒；.env 解析（注释/export/引号/空值）；优先级验证（系统属性 > .env > 配置文件） |
| `model.OpenAiModelClientTest`（7） | 用本地桩 HTTP 服务器验证 AgentScope `OpenAIChatModel` 调用链路：模型名与工具 JSON Schema 下发、`tool_calls` 解析为 `ToolUseBlock`、assistant `tool_calls` 与 `tool` 消息按 `tool_call_id` 回填、用量提取、缺失用量、请求路径归一化（仅域名 / 带前缀版本路径 / 完整接口路径，避免重复或缺失 `/v1`）、HTTP 401 与 AgentScope 异常经 `ModelInvoker.translate` 脱敏为安全错误码（不泄露 Key/响应体） |
| `task.TaskApiIntegrationTest`（9） | 真实 Spring 上下文（demo + H2 内存库）：MySQL 端到端与事件序号/统计/观测；分区回退与 warnings、重复 GET/刷新不触发采集；Docker 超时场景与「不推断主机宕机」；重复会话 409、取消幂等、终态后不追加事件/观测、取消后同会话新任务；直接探测 API 与校验/错误码；统一错误格式；SSE 完成后回放；SSE 实时进度与完成 |
| `task.TaskQueueLimitsIT`（1） | 有界线程池 + 有界队列：队列满 429 `queue_full` 并落为 FAILED；排队中取消幂等；运行任务 6 轮完成（事件连续递增）；取消后会话释放可再次提交 |
| `task.TaskTimeoutIT`（1） | 600ms 总超时：`TIMEOUT` + `task_timeout`、停止后续调用、等待超过慢速探针时长后无迟到覆盖/追加事件、探针并发配额释放、同会话可继续新任务 |
| `task.RateLimitIT`（1） | 每资产每分钟 2 次：直接探测第 3 次 429 `rate_limited`；模型工具路径返回结构化失败且任务给出明确说明；被拒请求不写入观测；其他资产不受影响 |

测试全程离线，不访问外网、真实主机或真实模型。

## 实际验证记录与未验证的真实依赖

**v2（AgentScope 迁移）实际运行并验证：**

- `npm --prefix frontend run build` → 构建成功（`frontend/dist`，页面副标题更新为「Java / AgentScope」）。
- `mvnw.cmd clean verify` → `Tests run: 81, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`（含 AgentScope 2.0.1 依赖解析、全部单元/集成测试与可执行 jar 打包）。
- `npm --prefix frontend ci`、`npm --prefix frontend run dev`（5174 端口与 `/api` 代理，历史基准中验证；本版前端仅修改副标题，开发配置未改动）。
- `mvnw.cmd "-DskipTests" spring-boot:run "-Dspring-boot.run.profiles=demo"` 从干净状态启动（自动建 H2 表；`-DskipTests` 仍编译主代码与测试代码）。
- **v2 快速验收（PowerShell 命令原样执行）**：`GET /` 返回 200；提交「检查示例主机的 MySQL 连接情况」返回 202；轮询同一 `taskId` 到达 `SUCCESS`，`rounds=3`、`toolCallCount=2`；事件序列 `task.started → tool.started(load_skill) → skill.loaded → tool.completed(load_skill) → tool.started(check_mysql) → tool.completed(check_mysql) → task.finished`；报告包含 142 / 151、连接占用率 94.04%、业务库 2 / 表 4 / 视图 1；观测记录 `example-linux/mysql/ok=true` 落库。
- **页面实测（无头 Chrome 驱动 `http://127.0.0.1:8082/`）**：演示模式徽标与资产下拉正常；提交 MySQL 问题后时间线显示 AgentScope 加载技能与调用工具、诊断报告与统计展示、观测面板自动刷新；`example-slow` 综合巡检执行中可取消，取消后状态稳定为 `CANCELLED` 且 3 秒后无迟到变化；取消后同会话再次提问成功；「开始新对话」清空消息并保留观测面板；全程无 JS 异常。
- demo 场景数值实测（自动化集成测试 + 手工）：MySQL 连接占用率 94.04%；回退分区 `/` 805.3 MB / 25% / inode 不可用 + warning；`example-slow` Docker `probe_timeout` 采集失败且不推断宕机；限流 429、队列满 429、会话 409、直接探测与取消幂等行为保持。
- AgentScope OpenAI 模型适配器对本地桩服务器的真实 HTTP 调用（见 `OpenAiModelClientTest`）以及 live 缺项快速失败校验（`LiveConfigurationTest`）。

**历史基准（v1，Spring AI 1.1.8，已被 v2 取代）：** 迁移前最后一次 `mvnw.cmd clean verify` 为 `Tests run: 78, Failures: 0, Errors: 0`；该结果不再代表当前版本，仅作为行为基线参考。

**未验证（缺少真实环境/密钥，按要求完成离线验收）：**

- **真实模型 API**：本机没有可用的 `MODEL_API_KEY`；`MODEL_BASE_URL` 需为 HTTPS 的 OpenAI Chat Completions 兼容服务且模型支持 tool calling。AgentScope `OpenAIChatModel` 的消息/工具/用量/错误映射已用本地桩服务器验证。
- **真实 SNMP 设备**：SNMP4J 会话的超时/重试与 GET/GETNEXT 收发需要可达的 SNMPv2c 主机与 community；OID 计算、回退、限流、截断等逻辑已用固定会话夹具验证。
- **真实 SSH 主机与 `~/.ssh/known_hosts`**：SSHJ 的连接、密码认证、主机密钥严格校验与固定 Docker 命令执行需要真实主机；输出解析、大小/超时限制、错误映射与连接参数校验已离线验证。
- **真实 MySQL 实例与只读监控账号**：需要真实实例与 DBA 创建的只读账号；固定查询、目录解析、截断、空值口径与脱敏已用假 SQL 会话验证。
- **live 应用 MySQL（`APP_DB_*`）**：`schema-mysql.sql` 与连接池仅在 H2（MySQL 模式）与单元测试层面验证，尚未在真实 MySQL 上实际建表运行。

真实联调前需要的条件：`MODEL_API_KEY` 与 HTTPS 模型地址、可达的 Linux 主机（SNMP community、SSH 账号且主机密钥已登记、只读 MySQL 监控账号）、独立的可写应用 MySQL 库与账号，以及按实际主机修改后的 `inventory.json` 和 `.env`。

## 参考目录与交付边界确认

- 所有新源码、构建产物、文档、配置、截图与测试数据均位于 `E:\code\internship\github\agentic-monitor-java`。
- 只读参考目录 `E:\code\internship\github\agentic-zabbix-public` 未被改动：`git -C ..\agentic-zabbix-public status --short` 无任何输出，其 Python 源码、测试、配置、Git 历史与数据保持原样；未向本项目复制真实 `.env`、`inventory.json`、`.data/`、密钥、虚拟环境或 `.git`。
- 可选扩展（多 Agent、Redis、MQ、线上部署等）未实施，按任务书留待以上验收全部通过后再评估。
