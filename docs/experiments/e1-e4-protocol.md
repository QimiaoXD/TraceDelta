# TraceDelta E1–E4 毕业论文对照实验协议

本文档定义毕业论文第 5 章（实验设计与结果分析）的四组对照实验协议、控制变量、评价指标公式及结果登记表。

> **实测数据来源声明**：下表数据均于 **2026-12-01** 在本机通过可复现命令真实采集（原始自动输出分别留档于 [results/e1-e4-latest.md](results/e1-e4-latest.md) 与 [results/e5-deepseek-live-latest.md](results/e5-deepseek-live-latest.md)），未经任何编造或篡改。

---

## 0. 实验环境元数据登记表

| 项目 | 记录值 |
|---|---|
| 主机型号 / CPU | Apple Silicon（`aarch64`，10 逻辑核心） |
| 操作系统 | Mac OS X 27.0.1（aarch64） |
| JDK 版本 | OpenJDK 64-Bit Server VM 21.0.13.1 |
| 数据库 / 缓存 | H2 2.3（MySQL 兼容模式，自动化基准）/ MySQL 8.0 + Redis 7（Docker Compose 集成实测） |
| 采集日期 | 2026-12-01 |
| 真实模型补充实验（E5） | DeepSeek `deepseek-chat`（`https://api.deepseek.com/v1`，3 轮重复测量） |

---

## 1. E1：并发调度策略与 Trace 写入方式对照（对应 RQ1）

### 1.1 研究问题与控制变量
- **RQ1**：在 I/O 密集型批量评测任务中，Java 21 虚拟线程结合三级并发控制能否相比串行与固定平台线程池提升吞吐或降低线程开销？有界异步批量 Trace 写入能否降低评测主路径阻塞耗时？
- **控制变量**：相同任务数 $N$、相同单任务模拟 I/O 延迟 $t_{\text{io}}$、同一台机器与 JVM、每组重复测量 $R$ 轮并报告均值与标准差。
- **严谨边界**：不预设虚拟线程在所有并发度下均绝对快于平台线程池；重点同时观察**吞吐、标准差与平台线程峰值**。

### 1.2 指标公式
- 吞吐量：$\text{Throughput} = \frac{N}{\bar{T} / 1000}\ (\text{tasks/s})$
- 样本标准差：$\sigma = \sqrt{\frac{1}{R}\sum_{r=1}^{R}(T_r - \bar{T})^2}$

### 1.3 结果登记表

#### E1a 并发调度对照（任务数 = 120，单任务模拟 I/O = 25 ms，重复 3 轮）
| 调度策略 | 并发上限 | 平均耗时 (ms) | 标准差 (ms) | 平均吞吐 (tasks/s) | 平台线程峰值 |
|---|---:|---:|---:|---:|---:|
| `SEQUENTIAL` | 1 | 3476.86 | 19.38 | 34.51 | 17 |
| `FIXED_THREAD_POOL(8)` | 8 | 433.15 | 0.99 | 277.04 | 23 |
| `FIXED_THREAD_POOL(32)` | 32 | 117.81 | 1.97 | 1018.57 | 47 |
| `VIRTUAL_THREADS(32)` | 32 | 118.15 | 5.03 | 1015.70 | 26 |
| `VIRTUAL_THREADS(64)` | 64 | 58.23 | 4.56 | 2060.86 | 26 |

#### E1b TraceSpan 写入方式对照（Span 数 = 300，`batchSize = 50`，真实 JDBC 落库）
| 写入方式 | 主路径提交耗时 (ms) | 全部落库总耗时 (ms) | SQL 批次数 | 丢弃数 |
|---|---:|---:|---:|---:|
| `SYNC_DIRECT`（逐条同步） | 58.73 | 58.73 | 300 | 0 |
| `BOUNDED_ASYNC_BATCH`（有界异步批量） | 29.47 | 29.57 | 260 | 0 |

---

## 2. E2：限流策略对照（对应 RQ1）

### 2.1 实验设计
- 构造滑动 1 秒窗口上限为 $Q_{\max}$ 的上游服务模拟器，超过阈值即返回 HTTP 429。
- 在相同总请求数与并发发送线程数下，对比三组策略：
  1. `NO_LIMIT`（不限流）
  2. `FIXED_RATE`（固定间隔发包）
  3. `TOKEN_BUCKET`（TraceDelta 令牌桶 `LocalTokenBucketRateLimiter`）

### 2.2 结果登记表（总请求 = 100，上游滑动窗口 QPS 上限 = 40 req/s，16 并发线程）
| 限流策略 | 总请求 | 成功数 | 429 拒绝数 | 429 比例 (%) | 耗时 (ms) | 有效吞吐 (ok/s) |
|---|---:|---:|---:|---:|---:|---:|
| `NO_LIMIT` | 100 | 40 | 60 | 60.00% | 0.21 | 40000.00（突发瞬时） |
| `FIXED_RATE` | 100 | 98 | 2 | 2.00% | 2479.04 | 39.53 |
| `TOKEN_BUCKET` | 100 | 100 | 0 | 0.00% | 2800.69 | 35.71 |

---

## 3. E3：故障恢复语义对照（对应 RQ2）

### 3.1 实验设计
- 在任务运行中途注入崩溃现场：总用例 $N$ 条（崩溃前已完成 `EXEC_SUCCEEDED` $N_{\text{done}}$ 条、崩溃瞬间处于 `RUNNING` 且已创建 `EvalAttempt(RUNNING)` $N_{\text{inflight}}$ 条、尚未开始 `PENDING` $N_{\text{pending}}$ 条）。
- 对比三种策略：
  1. `RESTART_FROM_SCRATCH`：无断点续跑，整批从头重跑（重复执行所有已完成用例）；
  2. `CASE_LEVEL_RECOVERY`：仅按用例终态跳过已完成用例，但不追踪单次 Attempt，无法告知用户崩溃瞬间可能已被上游计费的在途调用；
  3. `ATTEMPT_AWARE_RECOVERY`（TraceDelta `EvalRecoveryService`）：跳过已完成用例、将崩溃瞬间在途 Attempt 显式标为 `INTERRUPTED_UNKNOWN` 并在 Run/Result 上诚实披露 **At-Least-Once** 潜在重复计费风险。

### 3.2 结果登记表（总用例 = 50：崩溃前已完成 25，崩溃时在途 10，待执行 15）
| 恢复策略 | 恢复后执行用例数 | 重复执行已完成用例数 | 潜在重复计费披露数 (`INTERRUPTED_UNKNOWN`) | 实测恢复完成耗时 (ms) |
|---|---:|---:|---:|---:|
| `RESTART_FROM_SCRATCH` | 50 | 25 | 0（不区分） | — |
| `CASE_LEVEL_RECOVERY` | 25 | 0 | 0（未披露） | — |
| `ATTEMPT_AWARE_RECOVERY`（TraceDelta） | 25 | 0 | 10（100% 显式披露） | 69.23 |

---

## 4. E4：内置中文 RAG 检索与五维回归诊断对照（对应 RQ3）

### 4.1 实验设计
- **E4a（检索策略对照）**：在仓库内置 24 篇中文软件工程技术语料（`builtin-zh-tech-corpus.json`）与 20 题带 `expected_doc_ids` 的黄金测试集（`builtin-zh-rag-dataset.jsonl`）上，分别评估纯 Java 实现的 `BM25`（中文字符 bigram）、`VECTOR`（128 维 L2 归一化余弦相似度）与 `HYBRID`（$\alpha = 0.5$ 线性融合），固定 `topK = 3`。
- **E4b（退化检测对照）**：在包含无退化基线、功能退化（`mock-sloppy`）、性能退化（`mock-slow`）与 RAG 检索退化（降级语料库）的受控真值集合上，对比仅依赖「二值 Pass/Fail」与 TraceDelta「五维 Regression Diff（功能/质量/性能/成本/可靠性）+ Span 诊断线索（`RAG_MISSING_EXPECTED_DOC`）」的检出精确率（Precision）与召回率（Recall）。

### 4.2 指标公式
- $\text{Hit@}K = \mathbb{I}(\text{Top-}K \cap E \neq \emptyset)$
- $\text{Recall@}K = \frac{|\text{Top-}K \cap E|}{|E|}$
- $\text{MRR} = \frac{1}{|Q|}\sum_{q \in Q}\frac{1}{\text{rank}_q}$（未命中记 0）
- $\text{Precision} = \frac{TP}{TP + FP}$，$\text{Recall} = \frac{TP}{TP + FN}$

### 4.3 结果登记表

#### E4a 检索策略对照（Top-3，Mock 生成端确定性验证）
| 检索模式 | Top-K | 评测题数 | Hit@3 | Recall@3 | MRR | 平均检索耗时 (ms) | 答案通过率 |
|---|---:|---:|---:|---:|---:|---:|---:|
| `BM25` | 3 | 20 | 1.0000 | 1.0000 | 1.0000 | 7.00 | 0.8500 |
| `VECTOR` | 3 | 20 | 0.9500 | 0.9500 | 0.9250 | 18.00 | 0.8000 |
| `HYBRID` ($\alpha=0.5$) | 3 | 20 | 1.0000 | 1.0000 | 1.0000 | 6.00 | 0.8500 |

#### E4b 退化检出能力对照（5 个受控真值场景：无退化 / 功能 / 性能 / 可靠性 / RAG 检索退化）
| 对比方法 | Precision | Recall | RAG 未命中文档归因 (`RAG_MISSING_EXPECTED_DOC`) |
|---|---:|---:|---|
| 仅二值 Pass/Fail | 100.00% | 50.00% | 不支持 |
| TraceDelta 五维 Regression Diff | 100.00% | 100.00% | 已命中 |

---

## 5. E5：真实大模型补充实测

### 5.1 2026-12-01 历史首轮组合实验观测（留档）
- 原始历史报告（保留原貌，未篡改）：[results/e5-deepseek-live-latest.md](results/e5-deepseek-live-latest.md)
- **严谨口径说明**：该次历史采集为「**裸答＋规则（1 轮，因旧脚本误传 `promptTemplate` 而实际使用默认模板）**」与「**RAG＋规则＋Judge（3 轮）**」的组合观测值，且采于 V8 统一用量账本上线前（当时未将 Judge Tokens 计入 Run 总计），因此**仅作为早期端到端观测留档，不直接用作单变量因果结论**。

| 历史组合观测组 | 轮次 | 综合通过率 | 平均质量分 | Judge 通过率 / 均分 | 平均延迟 (ms) | 目标 Tokens（未含 Judge） |
|---|---:|---:|---:|---|---:|---:|
| Bare PROMPT＋规则（默认模板） | 1 | 0.5000 | 0.6750 | — | 8840 | 24773 |
| RAG HYBRID＋规则＋Judge | 3 | 0.9333 ± 0.0236 | 0.9750 ± 0.0090 | 1.0000 / 0.9917 ± 0.0059 | 1647.3 ± 45.9 | 13870 ± 80 |

### 5.2 修订版 E5 严格控制变量对照实测（2026-12-01 已采集）
- 实验脚本：[RealLlmExperimentTest.java](../../backend/src/test/java/io/tracedelta/benchmark/RealLlmExperimentTest.java)（零费用 Mock 流程回归测试见 [RealLlmExperimentPipelineTest.java](../../backend/src/test/java/io/tracedelta/benchmark/RealLlmExperimentPipelineTest.java)）。
- 原始自动报告：[results/e5-controlled-live-latest.md](results/e5-controlled-live-latest.md)（采集时间 `2026-12-01T15:45:38`，`deepseek-chat`，V8 统一用量账本：`inputPer1k=$0.00028`、`outputPer1k=$0.00042`）。
- 复现命令：
  ```bash
  TRACEDELTA_LIVE_API_KEY="your-api-key" \
    mvn -f backend/pom.xml test -Pbenchmark-live -Dbenchmark.writeReport=true
  ```

#### 三组严格对照汇总（A / B / C，各 3 轮均值 ± 标准差）

| 实验组 | 轮次 | 评分配置 | 综合通过率 | 平均质量分 | Judge 通过率 / 均分 | 平均延迟 (ms) | 目标 Tokens | Judge Tokens | 总 Tokens | 目标费用 ($) | Judge 费用 ($) | 总费用 ($) / 口径 |
|---|---:|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---|
| A. Bare PROMPT（`userPromptTemplate` 已校验） | 3 | 仅规则 | 0.4500 ± 0.0000 | 0.6000 ± 0.0000 | — | 2660.7 ± 63.2 | 5889 | 0 | 5889 | 0.002369 | 0.000000 | 0.002369 (`REPORTED`) |
| B. RAG HYBRID（与 A 同规则/同模型/同轮次） | 3 | 仅规则 | 0.9333 ± 0.0236 | 0.9667 ± 0.0118 | — | 1798.0 ± 37.2 | 13763 | 0 | 13763 | 0.004394 | 0.000000 | 0.004394 (`REPORTED`) |
| C. RAG HYBRID（隔离 Judge 增量与分项成本） | 3 | 规则 + Judge | 0.9333 ± 0.0236 | 0.9681 ± 0.0052 | 1.0000 / 0.9708 ± 0.0156 | 1622.3 ± 71.4 | 13792 | 11401 | 25193 | 0.004406 | 0.003346 | 0.007752 (`REPORTED`) |

#### 严格同口径 Diff（A 第 1 轮 vs B 第 1 轮）
- 评分配置兼容性：`true`，配对覆盖率：`100.00%`
- 可比交集通过率变化：`+0.5000`（基准 `0.4500` → 候选 `0.9500`）
- 五维退化统计：`F=0 Q=0 P=3 C=18 R=0`（纯 RAG 引入检索上下文导致单题成本上升 `C=18`，功能与质量零退化）

#### L2 离线重评（D 组 `RESCORE`，复用 B 组第 1 轮历史输出）

| 重评类型 | 目标 Tokens | Judge Tokens | 总费用 ($) | 费用口径 | 耗时 (s) |
|---|---:|---:|---:|---|---:|
| D1. 纯规则重评（`RESCORE`） | 0 | 0 | 0.0 | `KNOWN_ZERO` | 0.060 |
| D2. 规则 + Judge 重评（`RESCORE`） | 0 | 11432 | 0.003358 | `REPORTED` | 3.560 |
