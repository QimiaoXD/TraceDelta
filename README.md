# TraceDelta

[![TraceDelta CI](https://github.com/QimiaoXD/TraceDelta/actions/workflows/ci.yml/badge.svg)](https://github.com/QimiaoXD/TraceDelta/actions/workflows/ci.yml)

> Automated regression testing, quality gate, and execution-trace diagnosis for LLM / RAG applications.  
> 面向 Java 企业级 AI 应用的轻量化、可恢复、可复现、可追溯自动化质量保障平台。

**当前进度：M1–M5（全部 P0 + P1 核心闭环 + 审计加固 + 面试动线精修）已完成并合入 `main`**（后端 216 个常规单元测试 + E1–E4 本机基准套件 + E5 严格对照真实大模型实测、Flyway 迁移至 `V8`，Vue 3 控制台全模块交付并按路由拆包，GitHub Actions 自动运行单元测试、前端构建与真实 MySQL 8 / Redis 7 空库冒烟）。

> **诚实声明**：下方所有性能与质量指标均来自 2026-12-01 在明确硬件/JVM 环境下的真实可复现采集（见 [docs/experiments/README.md](docs/experiments/README.md)），零预设或编造数据。

### 控制台实拍预览（零 Key 演示：`mock-good → mock-slow`）

| 五维 Regression Diff 首屏（可比样本 · 主要退化 · Fail-Closed 门禁） | 候选 Trace 瀑布图（三段耗时口径 · Span 定位 · 返回保留状态） |
|---|---|
| ![Regression Diff 首屏实拍](docs/assets/diff-overview.png) | ![Trace 瀑布图实拍](docs/assets/trace-waterfall.png) |

---

## 1. 它解决什么问题

传统软件改完代码跑一遍 JUnit 就能确认是否改坏；但大模型应用输出具有随机性——改一句提示词、换一个模型或调整 RAG 检索策略后，质量变好还是退化，往往只能靠人工聊几句凭感觉判断。

TraceDelta 将大模型质量验证做成可复现、可追溯的工程闭环：

```text
不可变数据集版本（SHA-256 case_hash）
  → 高并发批量评测（虚拟线程 · 三级限流 · 断点恢复 · 预算熔断 · Prompt / HTTP / 中文 RAG 目标）
  → 执行链路追踪（OTel 风格 Trace/Span · RETRIEVAL/LLM/HTTP/EVALUATOR · 有界异步写入 · 自动脱敏）
  → 可插拔多维评分（6 种规则断言 + LLM-as-a-Judge + 零费用 L2 离线重评 RESCORE）
  → 五维 Regression Diff（功能/质量/性能/成本/可靠性 + 公平性校验 + 含未命中文档的 Span 诊断）
  → Fail-Closed 质量门禁放行判定（Run 级 / Diff 级 Quality Gate）与 Trace 瀑布图一键回放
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

### 进程重启前后状态恢复时序（At-Least-Once 边界）

```mermaid
sequenceDiagram
    participant Worker as 虚拟线程执行器
    participant DB as MySQL (eval_result / eval_attempt / eval_usage_record)
    participant Recovery as EvalRecoveryService (启动恢复)

    Note over Worker,DB: 阶段一：正常执行与崩溃窗口
    Worker->>DB: 用例 A：Attempt 成功 + 评分落库 (EXEC_SUCCEEDED)
    Worker->>DB: 用例 B：写入 Attempt (RUNNING) 并发起上游调用
    Note over Worker: 进程异常崩溃（用例 B 未落最终结果，用例 C 仍为 PENDING）

    Note over Recovery,DB: 阶段二：应用重启自动扫描未终结 Run
    Recovery->>DB: 加载 eval_usage_record 恢复累计预算与 Tokens
    Recovery->>DB: 将用例 B 在途 Attempt 标记为 INTERRUPTED_UNKNOWN
    Note over Recovery: 披露可能的重复外部计费（At-Least-Once）
    Recovery->>Worker: 跳过已完成的用例 A（0 重复调度）
    Recovery->>Worker: 受控重试用例 B（未超 maxAttempts）并继续执行用例 C
    Worker->>DB: 全部用例收敛后更新 Run 终态与聚合统计
```

---

## 3. 技术栈与项目结构

- **后端**：Java 21 · Spring Boot 3.4 · MyBatis-Plus · Flyway · MySQL 8 · Redis 7 · JUnit 5 + Mockito + MockMvc + OkHttp MockWebServer
- **前端**：Vue 3 · TypeScript · Vite · Pinia · Vue Router · Element Plus（Monochrome Precision Console，支持 Light / Dark / System 三态主题）
- **基础设施**：Docker Compose（MySQL 8 + Redis 7）

```text
backend/src/main/java/io/tracedelta/
├── auth/        # JWT 登录鉴权、种子管理员初始化、AES-GCM 密钥加密
├── dataset/     # 不可变数据集版本、JSON/JSONL/CSV 导入、SHA-256 case_hash
├── provider/    # 模型渠道管理、AES-GCM 密钥掩码、OpenAI 兼容客户端、4 档确定性 Mock（含 Judge & RAG 诚实拒答）
├── target/      # PromptTarget、带 SSRF 防护与加密请求头的 HttpTarget、RagTarget 注册表
├── runner/      # 虚拟线程调度器、三级并发/Redis Lua 令牌桶、EvalAttempt、崩溃恢复、预算熔断、L2 离线重评 RESCORE
├── trace/       # OTel 风格 Trace/Span、有界异步批量写入与背压计数、敏感凭证自动脱敏
├── evaluator/   # 可插拔规则评分器（6 种内置断言）+ LLM-as-a-Judge（1-5 归一化与防注入边界标签）
├── report/      # 持久化五维 Regression Diff、case_hash 公平性校验、规则化 Span 诊断（含 RAG 未命中文档归因）
├── gate/        # Run 级 / Diff 级 Fail-Closed 质量门禁引擎、自动触发监听与持久化 GateResult
├── rag/         # 内置 24 篇中文技术语料库 + 20 题黄金测试集、纯 Java bigram BM25 / 向量 / 混合检索与 RagTarget
└── common/      # 统一响应、异常体系、Jackson / MyBatis-Plus / 虚拟线程配置
```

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
- [x] **M5 Quality Gate、L2 离线重评、中文 RAG 靶场、LLM-as-a-Judge 与 E1–E4 实测套件**（[实现计划](docs/superpowers/plans/2026-11-29-m5-gate-rescore-rag-judge.md)）
  - Flyway `V7`（`quality_gate_rule`、`quality_gate_result`、`rag_corpus`、`rag_chunk` 与 `eval_run` 扩展字段）
  - Run 级 / Diff 级 Fail-Closed 质量门禁引擎、自动触发与持久化 `GateResult`
  - L2 离线重评（`RESCORE` Run 复用历史输出、零目标调用成本、源 Run 严格不可变）
  - 内置 24 篇中文技术语料库 + 20 题测试集、纯 Java BM25（字符 bigram）+ 余弦相似度 + 混合检索、`RagTarget`、`RETRIEVAL` Span 与 `RAG_MISSING_EXPECTED_DOC` 诊断线索
  - LLM-as-a-Judge（1–5 分归一化 `(s-1)/4`、`<candidate_output>` 边界标签防提示词注入、共享 Provider 令牌桶限流与预算追踪）
  - 毕业论文 E1–E4 可复现基准套件（`ThesisExperimentHarnessTest` + [实验协议](docs/experiments/e1-e4-protocol.md)）与 Vue 3 控制台全模块交付

---

## 5. 本地快速启动（面试官可复现的零 Key 演示）

> **启动范围说明**：`docker compose up -d` 仅启动基础设施（MySQL 8 绑定 `127.0.0.1:13306`、Redis 7 绑定 `127.0.0.1:6379`）；后端（`:8080`）与前端（`:5173`）在宿主机分步启动，便于本地调试与源码核验。本平台默认面向单机/单操作员本地验证工作台。

### 环境要求

- JDK 21 · Maven 3.9+ · Docker（或 OrbStack）· Node.js 20+

### 1）准备环境变量与基础设施

```bash
cp .env.example .env
# 按 .env 内注释生成并填入：
#   TRACEDELTA_MASTER_KEY  (openssl rand -base64 32)
#   TRACEDELTA_JWT_SECRET  (openssl rand -hex 32)
#   TRACEDELTA_ADMIN_PASSWORD

docker compose up -d      # 启动 MySQL 8（127.0.0.1:13306）与 Redis 7（127.0.0.1:6379）
```

> 安全提醒：`.env` 已被 `.gitignore` 忽略，**严禁提交任何真实主密钥或上游 API Key**。

### 2）启动后端（`:8080`，自动执行空库 Flyway `V1`–`V8` 迁移）

```bash
set -a && source .env && set +a
mvn -f backend/pom.xml spring-boot:run
```

> macOS Apple Silicon 使用 Homebrew keg-only JDK 21 时，可先导出：  
> `export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" && export PATH="$JAVA_HOME/bin:$PATH"`

### 3）启动前端控制台（`:5173`，`/api` 自动代理至 `:8080`）

```bash
npm --prefix frontend ci
npm --prefix frontend run dev
```

### 4）一键运行零 Key 完整演示（自动等待后端就绪并输出可点击入口）

另开终端执行：

```bash
node scripts/demo-zero-key.mjs
```

该脚本无需任何外部 API Key，自动轮询 `/actuator/health` 等待后端就绪，并依次完成：
1. 以种子管理员 `admin` 登录，幂等加载内置 24 篇中文 RAG 语料库与 20 题测试集；
2. 准备确定性 `demo-mock-good`（15ms）与 `demo-mock-slow`（260ms）渠道，并发完成基准与候选 RAG 评测；
3. 创建严格可比 Regression Diff（20/20 同 Key 同 Hash）并触发 Fail-Closed 质量门禁（校验拦截 `BLOCKED`）；
4. 校验候选 Trace 6-Span 链路并在终端直接打印可打开的 **Diff 报告首屏、用例诊断抽屉与候选 Trace 瀑布图** URL。

浏览器访问脚本输出的链接（或 `http://localhost:5173`），使用 `.env` 中的 `admin` 账号登录即可走完完整演示动线。

### 5）运行自动化测试、毕业论文基准套件与前端构建检查

```bash
# 后端全量常规测试（216 tests，默认排除 benchmark / benchmark-live，无需外部网络）
mvn -f backend/pom.xml test

# 毕业论文 E1–E4 可复现对照基准（quick 冒烟 / 正式采集并写入报告）
mvn -f backend/pom.xml test -Pbenchmark -Dbenchmark.quick=true
mvn -f backend/pom.xml test -Pbenchmark -Dbenchmark.writeReport=true

# 毕业论文 E5 严格控制变量付费实测（独立步骤，需临时注入真实 API Key，严禁入库）
TRACEDELTA_LIVE_API_KEY="your-key" mvn -f backend/pom.xml test -Pbenchmark-live -Dbenchmark.writeReport=true

# 前端 TypeScript 类型检查与生产构建
npm --prefix frontend run build
```

---

## 6. 零费用完整演示路径（M1–M5）

1. **数据集版本快照**：在「数据集」页新建数据集，以 JSONL/JSON 导入带断言（如 `json_valid`、`contains`）的用例创建 `v1`，查看每条用例的规范化 `case_hash`。
2. **确定性 Mock 渠道**：在「模型渠道」页分别创建 `mock-good`（基准）与 `mock-sloppy` / `mock-slow` / `mock-flaky`（候选），执行单次冒烟测试确认连通性。
3. **高并发评测、LLM Judge 与 L2 离线重评**：在「评测任务」页发起批量评测，观察 2 秒轮询进度、规则断言 + LLM Judge 评分明细与 Trace 瀑布图；在终态任务详情页一键发起「L2 离线重评」零成本切换评分策略。
4. **内置中文 RAG 靶场**：在「RAG 靶场」页一键加载内置 24 篇中文技术语料库与 20 题黄金测试集，在线体验 `BM25 / VECTOR / HYBRID` 检索，发起 `RAG` 评测查看 `Hit@K / Recall@K / MRR` 与 `RETRIEVAL` Span。
5. **五维 Regression Diff 与 Fail-Closed 质量门禁**：在「回归对比」页发起对比，查看五维退化卡片、`case_hash` 公平性校验与 `RAG_MISSING_EXPECTED_DOC` 等规则化 Span 诊断线索；在「质量门禁」页配置 Run 级 / Diff 级放行规则并验证 `PASS / FAIL` 门禁判定。

---

## 7. 实测数据摘要（2026-12-01 真实采集）

测试环境：Apple Silicon (`aarch64`, 10 核) · OpenJDK 21.0.13.1 · 完整协议与原始自动报告见 [e1-e4-protocol.md](docs/experiments/e1-e4-protocol.md)、[e1-e4-latest.md](docs/experiments/results/e1-e4-latest.md)、E5 严格对照实测报告 [e5-controlled-live-latest.md](docs/experiments/results/e5-controlled-live-latest.md) 与历史组合观测留档 [e5-deepseek-live-latest.md](docs/experiments/results/e5-deepseek-live-latest.md)。

| 实验 | 关键实测结论（严格标注前提与口径） |
|---|---|
| **E1 并发调度与 Trace 写入** | 120 任务 × 25ms 模拟 I/O（3 轮均值）：**等并发 32 对照**下，`FIXED_THREAD_POOL(32)` 吞吐 **1018.57 tasks/s**（平台线程峰值 **47**）vs `VIRTUAL_THREADS(32)` 吞吐 **1015.70 tasks/s**（平台线程峰值 **26**，同等吞吐下平台线程减少约 45%）；在模拟 I/O 下并发 64 对串行 1，`VIRTUAL_THREADS(64)` 吞吐 **2060.86 tasks/s**（较串行 34.51 tasks/s 约 **59.7×**，平台线程峰值仍为 **26**）。300 条 TraceSpan 写入中，有界异步批量主路径耗时 **29.47 ms**（较逐条同步 58.73 ms 约减半，0 丢弃） |
| **E2 限流策略** | 100 请求并发冲击 40 req/s 上游滑动窗：`NO_LIMIT` 429 拒绝率 **60.00%**，`FIXED_RATE` **2.00%**，TraceDelta `TOKEN_BUCKET` **0.00%**（100/100 成功） |
| **E3 故障恢复** | 50 用例崩溃注入（已完成 25 + 崩溃在途 10 + 待执行 15）：跳过全部 25 条已完成用例（0 重复执行），10 条在途调用 **100% 显式披露 `INTERRUPTED_UNKNOWN`**，恢复耗时 **69.23 ms** |
| **E4 检索与五维回归诊断** | 内置 24 篇中文语料 × 20 题测试集 Top-3：`BM25` / `HYBRID` 均达 `Hit@3 = 1.00 / Recall@3 = 1.00 / MRR = 1.00`；5 组受控故障注入下，仅二值 Pass/Fail 召回率 **50.00%**，TraceDelta 五维 Regression Diff **Precision 100% / Recall 100%** 并命中 `RAG_MISSING_EXPECTED_DOC` 归因 |
| **E5 真实 DeepSeek 严格对照实测（2026-12-01，V8 账本）** | `deepseek-chat` 内置 20 题测试集（每组 3 轮，同模型/同规则/同轮次，`userPromptTemplate` 快照已校验）：**A 组（Bare PROMPT 仅规则）**通过率 **45.00% ± 0.00%**（质量分 0.6000，平均延迟 2660.7 ± 63.2 ms，目标 5,889 tokens / \$0.002369 `REPORTED`）；**B 组（RAG HYBRID 仅规则）**通过率 **93.33% ± 2.36%**（质量分 0.9667 ± 0.0118，平均延迟 1798.0 ± 37.2 ms，目标 13,763 tokens / \$0.004394 `REPORTED`），纯 RAG 净增益 **+48.33 个百分点**，A vs B 严格同口径 Diff（`scoringConfigCompatible=true`、覆盖率 100%）通过率 **+50.00%**（`F=0 Q=0 P=3 C=18 R=0`）；**C 组（RAG + 规则 + Judge）**通过率 **93.33% ± 2.36%**（质量分 0.9681 ± 0.0052，Judge 通过率 100% / 均分 0.9708 ± 0.0156），目标 13,792 tokens（\$0.004406）+ Judge 11,401 tokens（\$0.003346）= 总计 **25,193 tokens（\$0.007752 `REPORTED`）**；**D 组（L2 离线 `RESCORE`）**纯规则重评 **0 tokens / \$0（`KNOWN_ZERO`）/ 0.060 s**，规则 + Judge 重评 **0 目标 + 11,432 Judge tokens / \$0.003358（`REPORTED`）/ 3.560 s**（早期首轮组合观测保留于 [e5-deepseek-live-latest.md](docs/experiments/results/e5-deepseek-live-latest.md)） |

---

## 8. 工程边界与一致性说明

- **外部调用恢复边界**：已持久化成功的用例**绝不重复调度**，结果通过唯一约束幂等写入；但若上游模型已返回并计费、应用在落库前崩溃，重启恢复会标记 `INTERRUPTED_UNKNOWN` 并受控重试（**At-Least-Once**），平台会在任务看板中显式披露「可能的重复费用」，不承诺对无幂等键外部 API 的 Exactly-Once。
- **预算熔断与费用口径边界**：Run 级用量账本（`eval_usage_record`）统一持久化目标（含重试）、LLM Judge 与外部 Embedding 消耗，重启恢复会完整加载历史已耗预算。预算熔断在超限后**停止派发新用例**，触发瞬间已在途并发执行的请求会自然完成并记账，因此最终累计费用/Tokens 可能略高于预算阈值。费用口径严格区分 `REPORTED`（实报定价）/ `ESTIMATED`（估算定价）/ `KNOWN_ZERO`（已知零费用）/ `UNKNOWN`（缺少定价的外部调用）；`TOTAL_COST_USD` 门禁遇到 `UNKNOWN` 时严格 **Fail-Closed 拦截**。
- **Diff 严格门禁可比性边界**：DIFF 级门禁强制执行可比性前置校验（共同用例数、同 `case_key` 同 `case_hash` 可比样本数、配对覆盖率默认 100%，以及涉及功能/质量判定时的评分配置兼容性），严格退化计数与通过率差均基于可比交集计算，防止零交集或删减失败用例导致误放行。
- **Mock 实验边界**：确定性 Mock 仅用于验证调度并发、限流、重试、崩溃恢复、账本计量与回归检测等工程机制，不能替代真实大模型的语义质量结论。
