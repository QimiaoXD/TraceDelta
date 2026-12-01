# TraceDelta E1–E4 实测基准报告（自动采集）

- 生成时间：`2026-12-01T14:03:28.223561`
- 运行模式：`full`
- JVM：`OpenJDK 64-Bit Server VM 21.0.13.1`
- OS / Arch：`Mac OS X 27.0.1 / aarch64`
- 可用 CPU 核心数：`10`

## E1 并发调度与 Trace 写入对照

参数：任务数 = 120，单任务模拟 I/O = 25 ms，重复轮次 = 3

| 调度策略 | 并发上限 | 平均耗时 (ms) | 标准差 (ms) | 平均吞吐 (tasks/s) | 平台线程峰值 |
|---|---:|---:|---:|---:|---:|
| SEQUENTIAL | 1 | 3476.86 | 19.38 | 34.51 | 17 |
| FIXED_THREAD_POOL(8) | 8 | 433.15 | 0.99 | 277.04 | 23 |
| FIXED_THREAD_POOL(32) | 32 | 117.81 | 1.97 | 1018.57 | 47 |
| VIRTUAL_THREADS(32) | 32 | 118.15 | 5.03 | 1015.70 | 26 |
| VIRTUAL_THREADS(64) | 64 | 58.23 | 4.56 | 2060.86 | 26 |

### E1b TraceSpan 写入方式对照（真实 JDBC 落库）

参数：Span 数 = 300，batchSize = 50

| 写入方式 | 主路径提交耗时 (ms) | 全部落库总耗时 (ms) | SQL 批次数 | 丢弃数 |
|---|---:|---:|---:|---:|
| SYNC_DIRECT（逐条同步） | 58.73 | 58.73 | 300 | 0 |
| BOUNDED_ASYNC_BATCH（有界异步批量） | 29.47 | 29.57 | 260 | 0 |


## E2 限流策略对照

参数：总请求数 = 100，上游滑动窗口 QPS 上限 = 40 req/s，并发发送线程 = 16

| 限流策略 | 总请求 | 成功数 | 429 拒绝数 | 429 比例 (%) | 耗时 (ms) | 有效吞吐 (ok/s) |
|---|---:|---:|---:|---:|---:|---:|
| NO_LIMIT | 100 | 40 | 60 | 60.00% | 0.21 | 40000.00 |
| FIXED_RATE | 100 | 98 | 2 | 2.00% | 2479.04 | 39.53 |
| TOKEN_BUCKET | 100 | 100 | 0 | 0.00% | 2800.69 | 35.71 |


## E3 故障恢复对照

故障注入场景：总用例 = 50（崩溃前已完成 25，崩溃时执行中 10，待执行 15）

| 恢复策略 | 恢复后执行用例数 | 重复执行已完成用例数 | 潜在重复计费披露数 (`INTERRUPTED_UNKNOWN`) | 实测恢复完成耗时 (ms) |
|---|---:|---:|---:|---:|
| RESTART_FROM_SCRATCH（基线参照） | 50 | 25 | 0（不区分） | - |
| CASE_LEVEL_RECOVERY（用例级跳过） | 25 | 0 | 0（未披露） | - |
| ATTEMPT_AWARE_RECOVERY（TraceDelta 实测） | 25 | 0 | 10（100% 显式披露） | 69.23 |


## E4 内置中文 RAG 检索与五维回归诊断对照

### E4a 内置 24 篇中文技术语料 × 20 题测试集（Top-3）

| 检索模式 | Top-K | 评测题数 | Hit@3 | Recall@3 | MRR | 平均检索耗时 (ms) | 答案通过率 |
|---|---:|---:|---:|---:|---:|---:|---:|
| BM25 | 3 | 20 | 1.0000 | 1.0000 | 1.0000 | 7.00 | 0.8500 |
| VECTOR | 3 | 20 | 0.9500 | 0.9500 | 0.9250 | 18.00 | 0.8000 |
| HYBRID | 3 | 20 | 1.0000 | 1.0000 | 1.0000 | 6.00 | 0.8500 |

### E4b 受控故障注入：二值 Pass/Fail vs 五维 Regression Diff

| 对照场景 | 真实退化 | 二值 Pass/Fail 检出 | 五维 Diff 检出 | 检出维度摘要 |
|---|---|---|---|---|
| No-Regression Baseline (good vs good) | 否 | 漏检/阴性 | 漏检/阴性 | `F=0 Q=0 P=0 C=0 R=0` |
| Functional Fault (good vs sloppy) | 是 | 检出 | 检出 | `F=7 Q=8 P=0 C=0 R=0` |
| Performance Fault (good vs slow) | 是 | 漏检/阴性 | 检出 | `F=0 Q=0 P=20 C=0 R=0` |
| Reliability Fault (good vs flaky) | 是 | 漏检/阴性 | 检出 | `F=0 Q=0 P=0 C=0 R=12` |
| RAG Retrieval Fault (full vs degraded corpus) | 是 | 检出 | 检出 | `F=17 Q=20 P=0 C=0 R=0` |

| 对比方法 | Precision | Recall | RAG 未命中文档归因 (`RAG_MISSING_EXPECTED_DOC`) |
|---|---:|---:|---|
| 仅二值 Pass/Fail | 100.00% | 50.00% | 不支持 |
| TraceDelta 五维 Regression Diff | 100.00% | 100.00% | 已命中 |


