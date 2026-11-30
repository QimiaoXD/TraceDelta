# TraceDelta E1–E4 毕业论文对照实验协议

本文档定义毕业论文第 5 章（实验设计与结果分析）的四组对照实验协议、控制变量、评价指标公式及结果登记表。

> **说明**：下表中所有实测单元格默认标注为 `待实测`。请运行 `mvn -f backend/pom.xml test -Pbenchmark -Dbenchmark.writeReport=true` 获取本机真实输出，再将实测值核对后填入论文表格。

---

## 0. 实验环境元数据登记表

| 项目 | 记录值 |
|---|---|
| 主机型号 / CPU | 待实测（自动采集） |
| 物理内存 | 待实测 |
| 操作系统与内核 | 待实测（自动采集） |
| JDK 版本 | 待实测（OpenJDK 21.x） |
| 数据库 / 缓存 | H2（自动化基准）/ MySQL 8.0 + Redis 7（Docker Compose 集成实测） |
| 代码提交 Commit SHA | 待实测 |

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

#### E1a 并发调度对照
| 调度策略 | 并发上限 | 平均耗时 (ms) | 标准差 (ms) | 平均吞吐 (tasks/s) | 平台线程峰值 |
|---|---:|---:|---:|---:|---:|
| `SEQUENTIAL` | 1 | 待实测 | 待实测 | 待实测 | 待实测 |
| `FIXED_THREAD_POOL(8)` | 8 | 待实测 | 待实测 | 待实测 | 待实测 |
| `FIXED_THREAD_POOL(32)` | 32 | 待实测 | 待实测 | 待实测 | 待实测 |
| `VIRTUAL_THREADS(32)` | 32 | 待实测 | 待实测 | 待实测 | 待实测 |
| `VIRTUAL_THREADS(64)` | 64 | 待实测 | 待实测 | 待实测 | 待实测 |

#### E1b TraceSpan 写入方式对照
| 写入方式 | 主路径提交耗时 (ms) | 全部落库总耗时 (ms) | SQL 批次数 | 丢弃数 |
|---|---:|---:|---:|---:|
| `SYNC_DIRECT`（逐条同步） | 待实测 | 待实测 | 待实测 | 待实测 |
| `BOUNDED_ASYNC_BATCH`（有界异步批量） | 待实测 | 待实测 | 待实测 | 待实测 |

---

## 2. E2：限流策略对照（对应 RQ1）

### 2.1 实验设计
- 构造滑动 1 秒窗口上限为 $Q_{\max}$ 的上游服务模拟器，超过阈值即返回 HTTP 429。
- 在相同总请求数与并发发送线程数下，对比三组策略：
  1. `NO_LIMIT`（不限流）
  2. `FIXED_RATE`（固定间隔发包）
  3. `TOKEN_BUCKET`（TraceDelta 令牌桶 `LocalTokenBucketRateLimiter`）

### 2.2 结果登记表
| 限流策略 | 总请求 | 成功数 | 429 拒绝数 | 429 比例 (%) | 耗时 (ms) | 有效吞吐 (ok/s) |
|---|---:|---:|---:|---:|---:|---:|
| `NO_LIMIT` | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| `FIXED_RATE` | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| `TOKEN_BUCKET` | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |

---

## 3. E3：故障恢复语义对照（对应 RQ2）

### 3.1 实验设计
- 在任务运行中途注入崩溃现场：总用例 $N$ 条（崩溃前已完成 `EXEC_SUCCEEDED` $N_{\text{done}}$ 条、崩溃瞬间处于 `RUNNING` 且已创建 `EvalAttempt(RUNNING)` $N_{\text{inflight}}$ 条、尚未开始 `PENDING` $N_{\text{pending}}$ 条）。
- 对比三种策略：
  1. `RESTART_FROM_SCRATCH`：无断点续跑，整批从头重跑（重复执行所有已完成用例）；
  2. `CASE_LEVEL_RECOVERY`：仅按用例终态跳过已完成用例，但不追踪单次 Attempt，无法告知用户崩溃瞬间可能已被上游计费的在途调用；
  3. `ATTEMPT_AWARE_RECOVERY`（TraceDelta `EvalRecoveryService`）：跳过已完成用例、将崩溃瞬间在途 Attempt 显式标为 `INTERRUPTED_UNKNOWN` 并在 Run/Result 上诚实披露 **At-Least-Once** 潜在重复计费风险。

### 3.2 结果登记表
| 恢复策略 | 恢复后执行用例数 | 重复执行已完成用例数 | 潜在重复计费披露数 (`INTERRUPTED_UNKNOWN`) | 实测恢复完成耗时 (ms) |
|---|---:|---:|---:|---:|
| `RESTART_FROM_SCRATCH` | 待实测 | 待实测 | 0（不区分） | — |
| `CASE_LEVEL_RECOVERY` | 待实测 | 0 | 0（未披露） | — |
| `ATTEMPT_AWARE_RECOVERY`（TraceDelta） | 待实测 | 0 | 待实测 | 待实测 |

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

#### E4a 检索策略对照（Top-3）
| 检索模式 | Top-K | 评测题数 | Hit@3 | Recall@3 | MRR | 平均检索耗时 (ms) | 答案通过率 |
|---|---:|---:|---:|---:|---:|---:|---:|
| `BM25` | 3 | 20 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| `VECTOR` | 3 | 20 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| `HYBRID` ($\alpha=0.5$) | 3 | 20 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |

#### E4b 退化检出能力对照
| 对比方法 | Precision | Recall | RAG 未命中文档归因 (`RAG_MISSING_EXPECTED_DOC`) |
|---|---:|---:|---|
| 仅二值 Pass/Fail | 待实测 | 待实测 | 不支持 |
| TraceDelta 五维 Regression Diff | 待实测 | 待实测 | 待实测 |
