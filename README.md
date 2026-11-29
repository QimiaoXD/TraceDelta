# TraceDelta

> Automated regression testing, quality gate, and execution-trace diagnosis for LLM / RAG applications.  
> 面向 Java 企业级 AI 应用的轻量化、可恢复、可复现、可追溯自动化质量保障平台。

**当前进度：M1–M4（全部 P0 核心闭环）已完成并合入 `main`**（后端 188 个单元测试、Flyway 数据库迁移至 `V6`，Vue 3 控制台同步交付）。  
**下一阶段：M5（P1：Quality Gate 质量门禁、L2 离线重评、内置中文 RAG 靶场、LLM-as-a-Judge 与毕业论文 E1–E4 对照实测准备）** 实现计划已定稿，即将于 `feat/m5-gate-rag-judge` 分支按 TDD 推进。

> **诚实声明**：吞吐量、延迟对比、故障恢复时长及真实模型评估数据将在 M5 完成 E1–E4 对照实测后如实补充；当前文档不包含任何预设或编造的性能指标。

---

## 1. 它解决什么问题

传统软件改完代码跑一遍 JUnit 就能确认是否改坏；但大模型应用输出具有随机性——改一句提示词、换一个模型或调整 RAG 检索策略后，质量变好还是退化，往往只能靠人工聊几句凭感觉判断。

TraceDelta 将大模型质量验证做成可复现、可追溯的工程闭环：

```text
不可变数据集版本（SHA-256 case_hash）
  → 高并发批量评测（虚拟线程 · 三级限流 · 断点恢复 · 预算熔断）
  → 执行链路追踪（OTel 风格 Trace/Span · 有界异步写入 · 自动脱敏）
  → 可插拔多维评分（规则断言 + 数值质量分；M5 接入 LLM-as-a-Judge 与 L2 重评）
  → 五维 Regression Diff（功能/质量/性能/成本/可靠性 + 公平性校验 + 规则化 Span 诊断）
  → 质量门禁放行判定（M5）与 Trace 瀑布图一键回放
```

---

## 2. 核心设计亮点

- **可靠的高并发评测调度引擎（核心一）**：基于 Java 21 虚拟线程，通过「全局并发 Semaphore → Run 级 Semaphore → Provider/Target 级 Redis Lua 令牌桶（支持自动降级为本机内存限流）」三级并发控制约束上游压力；引入 `EvalAttempt` 尝试表与 `(run_id, case_key)` 唯一约束幂等落库，支持进程崩溃后自动扫描恢复，并诚实披露外部模型调用的 **At-Least-Once** 边界与潜在重复费用。
- **版本回归分析与执行链路诊断引擎（核心二）**：数据集版本不可变追加、Run 配置冻结快照、规范化 SHA-256 `case_hash` 公平性校验；关键评测记录同步落库，诊断型 `TraceSpan` 走有界阻塞队列批量异步写入（满队列先同步回退、仍失败则计数并诚实标记 `traceIncomplete`）；五维 Regression Diff 结合规则化 Span 诊断线索，一键跳转基准/候选 Trace 瀑布图定位根因。
- **零费用确定性验证（Mock 优先）**：内置四种确定性 Mock 档位（`mock-good`、`mock-sloppy`、`mock-slow`、`mock-flaky`），无需任何 API Key 即可完整验证重试、限流、故障恢复、评分与五维回归检测。
- **纯 Java 模块化单体**：坚持单机 Docker 一键可跑，不拆微服务，不引入 ClickHouse / ES / 独立向量库等重型中间件。

详细设计见：
- 权威设计文档：[docs/superpowers/specs/2026-11-26-tracedelta-design.md](docs/superpowers/specs/2026-11-26-tracedelta-design.md)
- 前端控制台规范：[DESIGN.md](DESIGN.md) · 产品边界：[PRODUCT.md](PRODUCT.md)

---

## 3. 技术栈与项目结构

- **后端**：Java 21 · Spring Boot 3.4 · MyBatis-Plus · Flyway · MySQL 8 · Redis 7 · JUnit 5 + Mockito + MockMvc + OkHttp MockWebServer
- **前端**：Vue 3 · TypeScript · Vite · Pinia · Vue Router · Element Plus（Monochrome Precision Console，支持 Light / Dark / System 三态主题）
- **基础设施**：Docker Compose（MySQL 8 + Redis 7）

```text
backend/src/main/java/io/tracedelta/
├── auth/        # JWT 登录鉴权、种子管理员初始化、AES-GCM 密钥加密
├── dataset/     # 不可变数据集版本、JSON/JSONL/CSV 导入、SHA-256 case_hash
├── provider/    # 模型渠道管理、AES-GCM 密钥掩码、OpenAI 兼容客户端、4 档确定性 Mock
├── target/      # PromptTarget、带 SSRF 防护与加密请求头的 HttpTarget（M5 新增 RagTarget）
├── runner/      # 虚拟线程调度器、三级并发/Redis Lua 令牌桶、EvalAttempt、崩溃恢复、预算熔断
├── trace/       # OTel 风格 Trace/Span、有界异步批量写入与背压计数、敏感凭证自动脱敏
├── evaluator/   # 可插拔规则评分器注册表（6 种内置断言）、AND 通过口径与数值质量分（M5 新增 LLM Judge）
├── report/      # 持久化五维 Regression Diff、case_hash 公平性校验、规则化 Span 诊断分析器
└── common/      # 统一响应、异常体系、Jackson / MyBatis-Plus / 虚拟线程配置
```

> M5 将新增 `gate/`（Quality Gate 规则与持久化 `GateResult`）与 `rag/`（内置中文技术知识库与纯 Java BM25/向量/混合检索）。

---

## 4. 里程碑进度

- [x] **M1 基座、不可变数据集与确定性 Mock**（[实现计划](docs/superpowers/plans/2026-11-26-m1-foundation-dataset-mock.md)）
  - Spring Boot 3 + Flyway（`V1`–`V3`）+ JWT 登录 + AES-GCM 密钥加密
  - 数据集不可变追加版本、JSON / JSONL / CSV 导入校验与 `case_hash` 计算
  - 模型渠道 CRUD、OpenAI 兼容客户端、4 档确定性 Mock 与单次冒烟测试
- [x] **M2 高并发评测调度与可恢复引擎**（[实现计划](docs/superpowers/plans/2026-11-27-m2-eval-engine.md)）
  - Flyway `V4`（`eval_run`、`eval_result`、`eval_attempt`）
  - Java 21 虚拟线程并发执行、三级并发控制（全局 / Run 级 Semaphore + Redis Lua 令牌桶 + 本机内存降级）
  - 指数退避 + 抖动重试、任务/用例状态机、`INTERRUPTED_UNKNOWN` 启动崩溃恢复、Run 级费用/Token 预算熔断与 2 秒自动轮询看板
- [x] **M3 OTel 风格 Trace/Span 追踪与 `HttpTarget`**（[实现计划](docs/superpowers/plans/2026-11-28-m3-trace-http-target.md)）
  - Flyway `V5`（`trace_span`、`http_target`）
  - 有界阻塞队列异步批量写入、背压同步回退与丢弃计数（`traceIncomplete`）、敏感字段自动脱敏
  - 外部 HTTP 接口目标（SSRF 私网/回环/重定向拦截、加密请求头、JSON 安全模板与 JSONPath 提取）
  - 前端 Trace 瀑布图回放抽屉与全屏 `/traces/:traceId` 视图
- [x] **M4 可插拔规则评分器与五维 Regression Diff**（[实现计划](docs/superpowers/plans/2026-11-29-m4-evaluator-diff.md)）
  - Flyway `V6`（`eval_score`、`eval_diff_report`、`eval_diff_case`）
  - 策略模式 `RuleAssertionEvaluator` 与 6 种内置断言（`json_valid`、`contains`、`not_contains`、`exact_match`、防 ReDoS 保护 `regex`、`json_path_equals`），统一 `[0,1]` 质量分与 AND 通过口径，写入 `EVALUATOR` Span
  - 持久化五维回归对比（功能/质量/性能/成本/可靠性）、`case_hash` 公平性校验与规则化 Span 诊断线索，一键跳转基准/候选 Trace 瀑布图
- [ ] **M5 Quality Gate、L2 离线重评、中文 RAG 靶场、LLM-as-a-Judge 与 E1–E4 实测准备**（将在 `feat/m5-gate-rag-judge` 分支推进）
  - Run 级 / Diff 级质量门禁与持久化 `GateResult`
  - L2 离线重评（`RESCORE` Run 复用历史输出、零目标调用费用）
  - 内置中文技术语料库、Java BM25（字符 bigram）+ 余弦相似度 + 混合检索、`RETRIEVAL` Span 与「未命中参考文档」诊断线索
  - LLM-as-a-Judge（1–5 分归一化 `(s-1)/4`、边界标签防注入、共享 Provider 令牌桶限流）
  - 毕业论文 E1–E4 可复现对照实测框架与真实数据记录

---

## 5. 本地快速启动（零 API 费用演示）

### 环境要求

- JDK 21 · Maven 3.9+ · Docker（或 OrbStack）· Node.js 20+

### 1）准备环境变量与基础设施

```bash
cp .env.example .env
# 按 .env 内注释生成并填入：
#   TRACEDELTA_MASTER_KEY  (openssl rand -base64 32)
#   TRACEDELTA_JWT_SECRET  (openssl rand -hex 32)
#   TRACEDELTA_ADMIN_PASSWORD

docker compose up -d      # 启动 MySQL 8（宿主机端口 13306）与 Redis 7（端口 6379）
```

> 安全提醒：`.env` 已被 `.gitignore` 忽略，**严禁提交任何真实主密钥或上游 API Key**。

### 2）启动后端（`:8080`，自动执行 Flyway `V1`–`V6` 迁移）

```bash
set -a && source .env && set +a
mvn -f backend/pom.xml spring-boot:run
```

> macOS Apple Silicon 使用 Homebrew keg-only JDK 21 时，可先导出：  
> `export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" && export PATH="$JAVA_HOME/bin:$PATH"`

### 3）启动前端控制台（`:5173`，`/api` 自动代理至 `:8080`）

```bash
npm --prefix frontend install
npm --prefix frontend run dev
```

浏览器访问 `http://localhost:5173`，使用 `.env` 中配置的种子管理员账号（用户名 `admin`）登录即可。

### 4）运行自动化测试与前端构建检查

```bash
# 后端全量测试（基于 H2 MySQL 兼容模式 + MockWebServer，无需外部依赖）
mvn -f backend/pom.xml test

# 前端 TypeScript 类型检查与生产构建
npm --prefix frontend run build
```

---

## 6. 零费用完整演示路径（M1–M4）

1. **数据集版本快照**：在「数据集」页新建数据集，以 JSONL/JSON 导入带断言（如 `json_valid`、`contains`）的用例创建 `v1`，查看每条用例的规范化 `case_hash`。
2. **确定性 Mock 渠道**：在「模型渠道」页分别创建 `mock-good`（基准）与 `mock-sloppy` / `mock-slow` / `mock-flaky`（候选），执行单次冒烟测试确认连通性。
3. **高并发评测与评分明细**：在「评测任务」页分别基于基准与候选渠道发起批量评测，观察实时轮询进度、规则评分通过率、分断言通过率分布，以及用例抽屉里的 `EvalAttempt` 时间线与 Trace 瀑布图。
4. **五维 Regression Diff 与根因回放**：在「回归对比」页选择上述两次终态任务发起对比，查看五维退化汇总卡片、`case_hash` 公平性标记与规则化 Span 诊断线索，并一键跳转基准/候选 Trace 瀑布图对比执行链路。

---

## 7. 工程边界与一致性说明

- **外部调用恢复边界**：已持久化成功的用例**绝不重复调度**，结果通过唯一约束幂等写入；但若上游模型已返回并计费、应用在落库前崩溃，重启恢复会标记 `INTERRUPTED_UNKNOWN` 并受控重试（**At-Least-Once**），平台会在任务看板中显式披露「可能的重复费用」，不承诺对无幂等键外部 API 的 Exactly-Once。
- **Mock 实验边界**：确定性 Mock 仅用于验证调度并发、限流、重试、崩溃恢复与回归检测等工程机制，不能替代真实大模型的语义质量结论。
