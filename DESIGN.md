---
name: TraceDelta
description: 面向 M1–M5 全闭环能力的克制型开发者控制台设计规范
status: active
source: 2026-11-30 M5 同步版（新增质量门禁 Quality Gate、L2 离线重评、内置中文 RAG 靶场控制台与 LLM-as-a-Judge 评分展示）
---

# TraceDelta 设计规范

## 1. 产品与设计边界

TraceDelta 是单机优先的 Java AI 应用验证工作台。本版界面完整呈现已实现的 M1–M5 全链路能力：登录、不可变数据集版本及 JSON/JSONL/CSV 导入、模型渠道配置、四种确定性 Mock（含 Judge 模式与诚实 RAG 拒答）、单次冒烟测试、高并发评测任务（三级并发/限流、`EvalAttempt` 尝试时间线、重启故障恢复披露、预算熔断与 2 秒自动轮询看板）、OTel 风格 Trace/Span 有界异步写入与瀑布图回放（含自动脱敏与背压丢弃诚实披露）、带 SSRF 防护与请求头加密的外部 HTTP 接口目标（`HttpTarget`）、可插拔规则评分器 + LLM-as-a-Judge 联合评分、L2 离线重评（`RESCORE` 零目标调用成本）、内置中文 RAG 靶场（BM25 / 向量 / 混合检索与 `RETRIEVAL` Span）、五维 Regression Diff 回归对比（含 `case_hash` 公平性校验与含 `RAG_MISSING_EXPECTED_DOC` 的规则化 Span 诊断线索），以及 Run/Diff 级 Fail-Closed 质量门禁（Quality Gate）。任何尚待实测的论文数据或未规划的 P2 功能均不以假状态或演示数字出现。

视觉原则是 **Monochrome Precision Console**，操作原则是 **可核实的工程证据**。延续 Zinc 中性色、细边框、等宽技术元数据与克制动效；借鉴成熟开发者工具的信息层级，并遵守 Apple HIG 强调的清晰反馈与平台可用性。品牌识别来自版本快照、哈希、Mock 配置和明确的测试结果，而非装饰色。

技术边界：Vue 3 + TypeScript + Vite + Pinia + Vue Router + Element Plus；保留既有路由、API 契约、数据结构和 Light/Dark/System 三态主题。界面文案为简体中文，保留 `case_key`、`case_hash`、`JSONL`、`Mock`、`API Key` 等标准技术词。

## 2. 设计令牌

### 2.1 色彩与文字

| 语义 | Light | Dark | 用途 |
| --- | --- | --- | --- |
| `--td-bg-sidebar` | `#FAFAFA` | `#09090B` | 导航背景 |
| `--td-bg-canvas` | `#F4F4F5` | `#0C0C0E` | 工作区背景 |
| `--td-bg-surface` | `#FFFFFF` | `#111114` | 列表、表格、表单表面 |
| `--td-bg-elevated` | `#FFFFFF` | `#18181B` | 弹窗、抽屉 |
| `--td-bg-subtle` | `#F4F4F5` | `#18181B` | 输入槽、代码区域、表头 |
| `--td-text-primary` | `#09090B` | `#FAFAFA` | 标题、主值 |
| `--td-text-secondary` | `#52525B` | `#A1A1AA` | 正文说明、标签、时间、表头、重要元数据 |
| `--td-text-muted` | `#5E5E66` | `#A1A1AA` | 辅助提示与占位符（在 `#F4F4F5` 与 `#18181B` 上均 ≥ 5.9:1） |
| `--td-border` | `#E4E4E7` | `#27272A` | 1px 分割线 |
| `--td-border-strong` | `#D4D4D8` | `#52525B` | 控件轮廓与悬停 |
| `--td-focus` | `#18181B` | `#E4E4E7` | 2px 可见焦点环 |
| `--td-primary-bg` / `--td-primary-fg` | `#09090B` / `#FAFAFA` | `#FAFAFA` / `#09090B` | 主操作 |

深色表面上的旧弱文本 `#71717A` 对比度不足以承载有用信息（在 `#18181B` 上仅 3.67:1），故深色 `--td-text-muted` 提升到 `#A1A1AA`（6.9:1），浅色 `--td-text-muted` 调整为 `#5E5E66`（在 `#FFFFFF` 上 6.5:1，在 `#F4F4F5` 上 5.9:1），确保有用文字、表头、时间、帮助说明与占位符均达到 WCAG 2.2 AA 4.5:1。

状态色只用于有来源的结果：
- 成功：文本 `#047857`（Light，5.48:1）/ `#34D399`（Dark，10.2:1），图标/点 `#059669` / `#34D399`
- 警告：文本 `#B45309`（Light，5.02:1）/ `#FBBF24`（Dark，11.5:1）
- 失败：文本 `#BE123C`（Light，6.26:1）/ `#FB7185`（Dark，6.9:1）

每处状态都附文字与图标/形状，不只靠颜色。没有真实状态数据时不画状态圆点。

### 2.2 字体、间距与形状

- UI 字体：`Geist, Inter, -apple-system, BlinkMacSystemFont, PingFang SC, Noto Sans SC, sans-serif`。中文自然语言不得强制等宽。
- 技术元数据：`Geist Mono, JetBrains Mono, ui-monospace, SFMono-Regular, Menlo, monospace`，启用 `font-variant-numeric: tabular-nums`。适用于 `case_key`、`case_hash`、版本号、时间、Endpoint、模型名、Seed、JSON、耗时和密钥掩码。
- 页面标题 22px/600，区块标题 15–16px/600，正文 14px/400–500，表头与辅助信息至少 12px 且满足实际对比度。中文正文保持舒适行高 1.5。
- 间距使用 4/8/12/16/20/24px，页头与内容间约 20–24px。按钮 32–36px 高，输入框至少 34px；密集表格行 44–48px，保持足够点击目标与键盘焦点。
- 圆角：微标签 4px、按钮/输入 6px、数据面板 8px、弹窗 10px。常规卡片无投影，浮层使用克制阴影和清晰边框。动效约 150ms；尊重 `prefers-reduced-motion`。

## 3. 信息架构与布局

当前导航包含已实现的“数据集”、“模型渠道”、“外部接口”、“RAG 靶场”、“评测任务”、“回归对比”和“质量门禁”。登录后 App Shell 使用 228px 侧栏、48px 顶栏、最大 1280px 的内容区。页面标题、操作按钮、筛选和数据区域形成稳定次序；大量空白时也不拉伸单条记录来填满宽度。窄屏侧栏变抽屉，表格可在自身容器横向滚动，整页不得溢出。详情页在窄屏将版本侧栏折叠为顶部选择器。

### 3.1 登录

品牌名下用一行准确的 M1 定位文案；居中表单保留清晰标签、错误提示和主按钮。`.env`/环境变量提示仅在本地开发模式（`import.meta.env.DEV`）出现且不展示密码值，正式构建完全移除。登录中禁重复提交；认证失败给不泄露账户存在性的可修复反馈。三态主题切换可键盘操作。

### 3.2 数据集列表

页头为“数据集”及“新建数据集”；工具栏有搜索与结果计数。主体为单层紧凑表格：名称/说明、最新版本、用例数、更新时间及进入操作。其中名称/说明/创建时间来自 `GET /api/datasets`，最新版本/用例数/最近更新时间由前端按需读取既有 `GET /api/datasets/:id/versions` 可靠推导（无版本时明确显示“未导入”与 `0 条`）。列表适用于 1 条与多条记录。首次空态引导新建；搜索空态提供清除条件；加载失败提供重试。

### 3.3 数据集版本与用例

版本历史明确“当前选择”与“只读快照”，选中态同时使用左侧指示条、高亮背景与文字徽标（不只靠颜色）；每项显示版本号、真实创建时间和用例数。用例列表展示 `case_key`、问题摘要、断言数和短哈希；完整 `case_hash` 在检查器查看/复制，复制结果给明确反馈与 `aria-live` 播报。存在两个及以上版本时，支持按需计算并明确标注“本地计算的版本变化摘要（对比上一版）”。

### 3.4 导入新版本

保留 JSONL、JSON、CSV 格式切换、备注与示例。编辑区域显示物理行号；本地解析提供格式错误与行/列定位，按后端 `DatasetImportParser` 与 `DatasetService` 真实 schema 校验必填字段、忽略大小写重复 `case_key` 与断言结构。校验不在首次聚焦或空输入时过早报错。提交前摘要说明“将创建新版本”及本地解析条数；仅在服务端成功响应后显示真实版本号与条数。服务端错误保留用户输入并聚焦错误摘要。

### 3.5 模型渠道

渠道名称为主信息，类型标签 `Mock` / `OpenAI 兼容` 为中性文字，不从类型推断健康，页面载入后不出现无来源绿色圆点。配置细节按类型显示：Mock 档位与参数；OpenAI 兼容的模型、Endpoint 与只读 API Key 掩码（不可复制，避免误导）。单次冒烟测试按钮显示运行中、成功、失败或超时及时间/模型摘要；刷新后恢复“未在本次会话测试”。不展示 P95、成功率、调用量或成本统计。

### 3.6 新增/编辑渠道

首屏显示名称、类型和相应必填字段。Mock 预设以名称加简短行为说明呈现并与配置联动；可选 Mock 配置和定价 JSON 收在“高级配置”。OpenAI 兼容渠道才显示 Endpoint、模型和 API Key。切换类型提交时不附带不适用字段。JSON 在失焦或提交时校验，错误贴近字段。编辑时仅展示后端掩码，留空按既有 API 语义保留原密钥。有未保存输入时关闭需确认。

### 3.7 评测任务列表与运行看板（M2）

- 列表页展示任务名称、冻结的数据集版本/渠道/模型快照、状态标签（图标+文字）、真实进度（`completed/total`）、平均与 P95 延迟、总 Tokens 与估算费用、创建时间及进入看板入口；存在活跃任务（`PENDING`/`RUNNING`）时每 2 秒自动轮询并在全部进入终态或离开页面时停止。
- 新建评测弹窗冻结数据集版本快照、模型渠道与 Prompt 模板（`{{变量名}}`），并发度、最大尝试次数、限流速率/突发容量、费用与 Token 预算上限收在可展开的并发与熔断参数区。
- 评测看板展示真实进度条、指标摘要、可折叠冻结配置快照（严禁暴露任何 API Key 或敏感 HTTP 请求头）、取消任务（需二次确认）及用例结果表；仅在后端真实标记触发时展示诚实工程提示条（`INTERRUPTED_UNKNOWN` At-Least-Once 恢复与重复计费提示、预算熔断提示、Redis 本地降级提示、有界异步 Trace 丢弃提示）；点击任意用例可在右侧抽屉切换查看 **Trace 瀑布图** 与 **EvalAttempt 尝试时间线**，并支持跳转全屏 `/traces/:traceId` 回放。

### 3.8 外部接口目标与 Trace 瀑布图回放（M3）

- **外部接口（`/http-targets`）**：支持配置外部 HTTP/HTTPS AI 服务（方法、URL、AES-GCM 加密请求头、`{{变量名}}` JSON 安全模板、JSONPath 响应提取路径与默认超时），明确提示默认开启 SSRF 防护（拦截私网/回环/元数据地址与 `3xx` 重定向），并提供带自定义样例 JSON 的单次冒烟测试弹窗。
- **Trace 瀑布图（抽屉与 `/traces/:traceId`）**：以单色调树形时间轴展示 `CASE_ROOT → ATTEMPT → PROMPT_RENDER / TEMPLATE_RENDER → LLM_CALL / HTTP_CALL` 及 `EVALUATOR` 父子 Span，标注相对偏移、耗时与 TTFT 刻度；点击任意 Span 查看 OTel 语义属性（`gen_ai.*` / `http.*` / `tracedelta.score.*`）与已自动脱敏的输入/输出载荷。

### 3.9 规则评分明细与五维回归对比报告（M4）

- **规则评分展示（`RunsView` / `RunDetailView`）**：新建评测可开关「自动规则评分」（默认开启）；看板展示真实评分通过率（AND 口径）、平均质量分与各断言类型通过率分布（区分 `json_valid` 格式错与 `contains` 内容错），无断言或关闭评分时诚实显示「未评分」；用例抽屉新增「评分明细」标签页。
- **回归对比列表与报告页（`/diffs`、`/diffs/:id`）**：支持选择两次终态任务及可展开的五维阈值/防抖参数发起持久化对比；报告页顶部在 `unfairCases > 0` 时展示 `case_hash` 非公平对比警示条，展示 Run 级总体指标变化、5 张可点击筛选的维度退化卡（功能/质量/性能/成本/可靠性）、分断言通过率对比表与逐题 Diff 表；用例诊断抽屉展示规则化 Span 诊断线索并支持一键跳转基准与候选 Trace 瀑布图。

### 3.10 质量门禁、L2 离线重评、RAG 靶场与 LLM-as-a-Judge（M5）

- **质量门禁（`/gates` 与 Run/Diff 详情页内联卡片）**：支持 `RUN`（如 `PASS_RATE`、`AVG_QUALITY_SCORE`、`P95_LATENCY_MS`、`TOTAL_COST_USD`、`EXEC_FAILURE_RATE`）与 `DIFF`（如五维退化计数、`PASS_RATE_DELTA`）两类规则的 CRUD，条件遵循 **Fail-Closed**（缺失指标直接判失败）与历史规则快照不可变；在 `RunDetailView` 与 `DiffDetailView` 内联展示最新 `GateResult` 并支持随时手动触发门禁判定或创建任务/Diff 时自动评估。
- **L2 离线重评（`RunDetailView`）**：任一终态 Run 可发起「L2 离线重评」生成 `RESCORE` Run，复用历史输出、零目标调用成本，详情页顶部展示指向 `sourceRunId` 的血缘横幅，源 Run 保持严格不可变。
- **内置中文 RAG 靶场（`/rag-corpora` 与 `RunsView`/`RunDetailView`）**：一键加载内置 24 篇中文技术语料库与 20 题测试集（幂等），支持新建自定义语料、在线 `BM25 / VECTOR / HYBRID` 交互检索与重新向量化；评测任务支持 `RAG` 目标并展示 `Hit@K / Recall@K / MRR / 平均检索耗时` 指标带，Trace 瀑布图展示 `RETRIEVAL` Span，Diff 诊断抽屉高亮 `RAG_MISSING_EXPECTED_DOC` 缺失文档线索。
- **LLM-as-a-Judge（`RunsView` / `RunDetailView`）**：新建评测或 L2 重评时可勾选启用裁判模型（自定义评分准则、1–5 分制默认 `>= 4` 通过，归一化 `(s-1)/4`），在用例检查器中展示 Judge 原始分、归一化分与评语理由。

## 4. 状态语义

| 维度 | 示例 | 可展示条件 | 呈现方式 |
| --- | --- | --- | --- |
| 渠道类型 | `Mock`、`OpenAI 兼容` | 配置字段真实存在 | 中性文字标签，不用成功色 |
| Mock 行为 | `mock-good`、`mock-sloppy`、`mock-slow`、`mock-flaky` | 配置真实存在 | 档位名 + 行为说明；`slow`/`flaky` 不自动标故障 |
| 配置状态 | 已配置、缺字段 | 基于必填字段推导，标明来源 | 中性或警告文字 + 图标 |
| 单次冒烟结果 | 测试中、成功、失败、超时、未测试 | 当前请求的真实响应或临时交互态 | 明确“本次测试”与时间；包含错误/响应摘要 |
| 评测任务与用例状态 | `排队中`、`运行中`、`已完成`、`部分失败`、`已失败`、`已取消`；`执行成功`、`执行失败`、`已跳过`；`RESCORE` | 来自 `/api/runs` 持久化状态与 2 秒轮询 | 状态色 + 图标 + 中文文案；附真实计数与 `EvalAttempt` 证据 |
| 外部接口与 Trace 链路 | `HttpTarget` 冒烟、`RETRIEVAL` / `LLM_CALL` / `HTTP_CALL` Span `OK` / `ERROR`、Trace 不完整提示 | 来自 `/api/http-targets` 与 `/api/traces` 真实响应 | 单色调瀑布条（仅 `ERROR` 用失败色），`traceIncomplete` 时展示诚实警告条 |
| 规则评分、LLM Judge 与五维回归 | `通过` / `不通过` / `未评分`、Judge 1–5 分与评语、五维退化标签、`非公平` 标记、`RAG_MISSING_EXPECTED_DOC` 线索 | 来自 `/api/runs/*/scores`、`/score-breakdown` 与 `/api/diffs` 真实持久化数据 | 图标 + 中文状态 + 等宽分值/变化量；公平性变更与 Trace 丢弃必须显式披露 |
| 质量门禁与 RAG 靶场 | 门禁 `PASS` / `FAIL`（Fail-Closed）、`Hit@K / Recall@K / MRR`、检索模式标签 | 来自 `/api/gates/*` 与 `/api/rag/*` 真实持久化结果 | 状态徽标 + 逐条规则实际值/阈值明细，无真实评估记录时显式展示“尚未执行门禁” |

## 5. 可访问性与完整状态

- Tab 顺序遵循视觉顺序；行跳转、复制、菜单、主题切换和格式切换均可键盘操作。可点击行使用原生链接或按钮语义；行内操作不触发外层导航。
- 弹窗打开后焦点进入标题或首个字段，关闭后回到触发元素；Esc、Tab 约束和长弹窗内部滚动可用。提交错误时焦点移到错误摘要或首个错误字段。
- 主题三选一使用 `radiogroup` / `radio` 语义，支持方向键切换；System 随系统变化，首屏渲染前解析并同步 Element Plus 弹层。焦点环至少 2px 且不被顶栏遮挡。
- 每个数据视图覆盖加载、首次为空、筛选为空、失败（可重试）、成功和提交中。异步反馈通过 `aria-live="polite"` 播报，避免图标或颜色单独传达信息。
- 在 1440/1024/768/375 CSS px、200% 缩放、Light/Dark/System 与键盘路径下实测检查。

## 6. 求职演示规范

演示围绕已实现闭环：登录、创建数据集、导入两个不可变版本、查看 `case_hash`、配置确定性 Mock 并执行单次冒烟测试、查看 OpenAI 兼容渠道的密钥掩码。README 与演示记录引用真实截图、请求/响应和操作步骤。性能数字、恢复时长、测试覆盖率、五维回归结果及质量门禁只有真实测量或对应里程碑实现后才能展示。对外部 LLM 调用只描述其真实语义，不承诺 Exactly-Once。
