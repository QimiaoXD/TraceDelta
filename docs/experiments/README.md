# TraceDelta 毕业论文对照实测指南（E1–E4）

本目录存放 TraceDelta 毕业论文四组核心对照实验（**E1 并发调度与 Trace 写入**、**E2 限流策略**、**E3 故障恢复**、**E4 内置中文 RAG 检索与五维回归诊断**）的实验协议、复现命令与真实采集报告存放说明。

> **诚实性铁律**：仓库代码与文档中**绝不预填或编造任何性能、吞吐、延迟或准确率数字**。所有用于论文、答辩 PPT 与 README 的数据，必须通过下方可复现命令在明确记录的硬件与 JVM 环境下真实测量后填入。

## 1. 环境准备

在 macOS Apple Silicon（Homebrew JDK 21）或 Linux（JDK 21）下：

```bash
export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
java -version
```

确保基础单元测试与构建均通过（日常 `mvn test` 默认排除 `@Tag("benchmark")` 以保持秒级反馈）：

```bash
mvn -f backend/pom.xml test
```

## 2. 一键运行 E1–E4 可复现基准套件

实验入口类：[ThesisExperimentHarnessTest.java](../../backend/src/test/java/io/tracedelta/benchmark/ThesisExperimentHarnessTest.java)（标注 `@Tag("benchmark")`）。

### 快速冒烟模式（约 10 秒，用于开发验证脚本链路）

```bash
mvn -f backend/pom.xml test -Pbenchmark -Dbenchmark.quick=true
```

### 正式毕业论文实测模式（完整样本量 + 多轮均值/标准差）

```bash
mvn -f backend/pom.xml test -Pbenchmark -Dbenchmark.writeReport=true
```

### 真实大模型补充实测模式（E5：严格控制变量 A/B/C/D，默认 DeepSeek）

先可用零费用 Mock 验证整套 E5 采集流程（含 `userPromptTemplate` 快照生效、A/B 同口径 Diff 与 V8 目标/Judge 分项计量）：

```bash
mvn -f backend/pom.xml test -Dtest=RealLlmExperimentPipelineTest
```

确认流程无误后，再通过临时环境变量注入 API Key 执行付费实测（**严禁将密钥写入文件或提交到 Git**）：

```bash
TRACEDELTA_LIVE_API_KEY="your-api-key" \
  mvn -f backend/pom.xml test -Pbenchmark-live -Dbenchmark.writeReport=true
```

运行完成后，真实采集报告会自动写入：
- 临时构建目录：`backend/target/benchmark-results/`
- 论文数据目录（仅当指定 `-Dbenchmark.writeReport=true`）：
  - E1–E4 本机基准：[results/e1-e4-latest.md](results/e1-e4-latest.md)
  - E5 历史组合观测留档（2026-12-01）：[results/e5-deepseek-live-latest.md](results/e5-deepseek-live-latest.md)
  - E5 修订版严格对照实测报告（2026-12-01，V8 账本）：[results/e5-controlled-live-latest.md](results/e5-controlled-live-latest.md)

报告顶部会自动记录当前运行的 **时间戳、JVM 版本、OS/Arch、CPU 核心数**，便于论文中完整交代实验环境并支持复核。

## 3. 真实大模型补充实验注意事项

- E1、E2、E3 与 E4 的 Mock 跑法用于**零成本、确定性地验证工程机制**（并发、限流、状态机恢复、五维对比与检索管线）。
- 若在论文中补充真实商用 LLM / Embedding 模型（如 DeepSeek、Qwen、OpenAI 等 OpenAI 兼容渠道）的质量评测或 LLM-as-a-Judge 评测：
  1. API Key 仅通过控制台加密落库（由本地 `.env` 的 `TRACEDELTA_MASTER_KEY` 保护），严禁写入脚本或 Git 历史；
  2. 真实模型存在采样随机性，每组配置建议重复运行 **至少 3 次**，报告均值与波动区间（标准差或 min–max），并在文中写明具体模型版本、温度与评测日期。
