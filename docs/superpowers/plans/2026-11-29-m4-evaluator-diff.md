# TraceDelta M4（可插拔规则评分器、五维 Regression Diff 与规则化 Span 诊断）Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver TraceDelta's pluggable rule-based evaluation engine (AND pass semantics + normalized `[0,1]` quality score + per-evaluator pass-rate breakdown + `EVALUATOR` Span), persistent five-dimensional Regression Diff engine with `case_hash` fairness checks and deterministic rule-based Span diagnostics, and the Monochrome Precision Console UI for scoring details and regression diff reports with one-click Trace waterfall replay.

**Architecture:** Pure Java 21 modular monolith adding two new packages — `io.tracedelta.evaluator` (strategy-based `RuleAssertionEvaluator` registry + 6 built-in rule evaluators + `EvaluationOrchestrator` writing `eval_score` synchronously and emitting `EVALUATOR` spans) and `io.tracedelta.report` (`RegressionDiffEngine` + `SpanDiagnosticAnalyzer` + persisted `eval_diff_report`/`eval_diff_case` + `/api/diffs` REST API) — integrated cleanly into `io.tracedelta.runner` without breaking M1–M3 contracts. Flyway `V6__init_evaluator_and_diff.sql` evolves `eval_run`/`eval_result` and creates `eval_score`, `eval_diff_report`, and `eval_diff_case`; Vue 3 adds scoring views in `RunsView`/`RunDetailView` and two new pages (`DiffsView`, `DiffDetailView`) with one-click Trace jumps.

**Tech Stack:** Java 21, Spring Boot 3.4.3, MyBatis-Plus 3.5.10.1, Flyway, MySQL 8 / H2 (`MODE=MySQL;DATABASE_TO_LOWER=TRUE`), Jackson (`ObjectMapper`), JUnit 5 + Mockito + MockMvc, Vue 3 + TypeScript + Vite + Pinia + Vue Router + Element Plus.

**Spec:** `docs/superpowers/specs/2026-11-26-tracedelta-design.md` (Sections 2, 3.1, 4.3, 4.5, 4.6, 4.7, 4.11 A/B/C/D/F/G, 7, 10) + `DESIGN.md` + `PRODUCT.md`

## Global Constraints

- Pure Java modular monolith (`io.tracedelta.*`); no microservices, no ClickHouse/ES/Kafka/external vector DB.
- `eval_score`, `eval_diff_report`, and `eval_diff_case` are critical records written synchronously and reliably (unlike diagnostic `trace_span`).
- **Execution vs. Scoring separation (Spec 4.11 D):** Scoring runs ONLY on `EXEC_SUCCEEDED` cases. Assertion failures (`scoreConclusion = FAILED`) must NEVER mark a case `EXEC_FAILED` or mark `EvalRun.status = PARTIAL_FAILED`.
- **Unified numeric score (Spec 4.11 B):** Every evaluator outputs `score ∈ [0, 1]` (`DECIMAL(6,4)`) and `passed`; rule assertions score `1.0000` (pass) or `0.0000` (fail); case `quality_score` is the arithmetic mean of all enabled score items; case `score_conclusion = PASSED` iff ALL enabled score items pass (AND), `UNSCORED` when scoring is disabled or the case has 0 assertions.
- **Rule-based diagnostics only (Spec 4.11 C):** Diagnostic clues come strictly from deterministic comparison of `trace_span`, `eval_score`, and `eval_result` between Base and Candidate runs — zero AI guessing.
- Flyway migration `V6__init_evaluator_and_diff.sql` must execute cleanly on both MySQL 8 and H2 (`MODE=MySQL;DATABASE_TO_LOWER=TRUE`).
- Strict TDD per task: write failing test (RED) → minimal implementation (GREEN) → run `mvn test` (and `npm run build` for frontend) → bilingual English/Simplified-Chinese commit and push to `feat/m4-evaluator-diff`.
- Frontend strictly follows `DESIGN.md` Monochrome Precision Console: Zinc neutrals, 1px borders, `tabular-nums` mono metadata, Light/Dark/System themes, WCAG 2.2 AA contrast, icon+text status badges, and zero fake M5 controls (Quality Gate, L2 Rescore, RAG, LLM Judge remain hidden until M5).
- Local macOS Apple Silicon toolchain: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"`, `PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH"`, Maven `/opt/homebrew/bin/mvn`.

## Review Focus

1. **Execution Failure vs. Scoring Failure Boundary:** An `EXEC_SUCCEEDED` case whose assertions fail must persist `status=EXEC_SUCCEEDED`, `scoreConclusion=FAILED`, must NOT flip `EvalRun.status` to `PARTIAL_FAILED`, and in Diff must count under `functionalRegressed` (NOT `reliabilityRegressed`); conversely an `EXEC_FAILED` case stays `scoreConclusion=UNSCORED` and counts under `reliabilityRegressed` (NOT `functionalRegressed`) (pinned in Task 3 & Task 4 tests).
2. **Zero-Base Division Safety & Noise-Floor Suppression:** Fast Mock runs often have `latencyMs = 0`, `tokens = 0`, or `estimatedCostUsd = 0.000000`; Diff ratio calculation must never throw `ArithmeticException`, and tiny latency/token/cost jitter (`1ms -> 3ms`) must be suppressed by configurable minimum deltas (`latencyMinDeltaMs`, `tokenMinDelta`, `costMinDeltaUsd`) (pinned in Task 4 tests).
3. **Fail-Closed Evaluators (Bad Regex, ReDoS & Unknown Types):** Invalid regex syntax, catastrophic backtracking patterns, non-JSON output for `json_path_equals`, or unknown assertion types (`tool_call`) must return `passed=false, score=0.0000` with an explicit reason and must NEVER crash `EvalCaseWorker` or hang a virtual thread (pinned in Task 2 tests).
4. **Backward Compatibility & Unscored Run Honesty:** Deserializing M2/M3 `CaseSnapshot` JSON lacking `assertionsJson`/`expectedDocIdsJson`, running with `ruleEvalEnabled=false`, or evaluating 0-assertion cases must cleanly produce `UNSCORED` (`qualityScore=null`, `passRate=null` when `scoredCases==0`) without NPE or fake `100%` pass rate (pinned in Task 1 & Task 3 tests).
5. **Diff Preconditions & Transactional Cascade Cleanup:** `POST /api/diffs` must reject `baseRunId == candidateRunId` (`400 VALIDATION_ERROR`) and any non-terminal (`PENDING`/`RUNNING`) run (`409 INVALID_STATE`); `DELETE /api/runs/{id}` must transactionally delete `eval_score` and any `eval_diff_case`/`eval_diff_report` referencing that run so no orphaned records or broken trace links remain (pinned in Task 3 & Task 5 tests).

---

## File Structure Overview

### Backend (`backend/src/main/...`)
- `resources/db/migration/V6__init_evaluator_and_diff.sql` — evolve `eval_run`/`eval_result`, create `eval_score`, `eval_diff_report`, `eval_diff_case` tables & indexes
- `resources/application.yml` & `test/resources/application-test.yml` — add `tracedelta.diff.*` default threshold properties
- `java/io/tracedelta/target/CaseSnapshot.java` — add `assertionsJson` and `expectedDocIdsJson` (with `@JsonIgnoreProperties(ignoreUnknown = true)` & 5-arg legacy constructor)
- `java/io/tracedelta/evaluator/`
  - `EvaluationConfigSnapshot.java` — frozen run-level evaluator config record (`ruleEvalEnabled`)
  - `RuleEvalContext.java` — input record passed to each `RuleAssertionEvaluator`
  - `RuleEvalOutcome.java` — normalized output record (`score ∈ [0,1]`, `passed`, `reason`, `detail`)
  - `RuleAssertionEvaluator.java` — pluggable strategy interface (`type()`, `evaluate(RuleEvalContext)`)
  - `RuleEvaluatorRegistry.java` — Spring-wired registry mapping canonical type name → `RuleAssertionEvaluator`
  - `JsonValidEvaluator.java` — strict JSON validity check (rejects trailing tokens; optional `params.rootType`: `object`/`array`)
  - `ContainsEvaluator.java` — substring / multi-keyword check (`params.caseSensitive`, `params.mode`: `all`/`any`)
  - `NotContainsEvaluator.java` — forbidden substring / keyword check (`params.caseSensitive`)
  - `ExactMatchEvaluator.java` — exact text comparison with fallback to `referenceAnswer` (`params.trim`, `params.caseSensitive`, `params.normalizeWhitespace`)
  - `RegexEvaluator.java` — regex matching with syntax guard + bounded-step ReDoS protection (`params.fullMatch`, `params.caseSensitive`)
  - `JsonPathEqualsEvaluator.java` — JSONPath value equality reusing `JsonPathExtractor` (`params.path`, `params.trim`, `params.caseSensitive`)
  - `EvalScoreEntity.java` — MyBatis-Plus entity for `eval_score`
  - `EvalScoreMapper.java` — queries by result/run, delete-by-result/run, and SQL aggregation by `evaluator_type`
  - `EvaluatorBreakdownRow.java` & `EvaluatorBreakdownView.java` — per-evaluator pass-rate & avg-score projection/DTO
  - `EvalScoreView.java` — REST view for a single score row
  - `CaseScoreSummary.java` — return value of `EvaluationOrchestrator` (`scoreConclusion`, `qualityScore`, `totalAssertions`, `passedAssertions`, `firstFailedType`, `firstFailedReason`, `scores`)
  - `EvaluationOrchestrator.java` — runs frozen case assertions, enforces AND pass & mean quality score, persists `eval_score` idempotently in a transaction
- `java/io/tracedelta/runner/`
  - `EvalRunEntity.java`, `EvalRunSummaryView.java`, `EvalRunDetailView.java` — add `ruleEvalEnabled`, `evaluatorConfigSnapshotJson`, `scoredCases`, `passedCases`, `scoreFailedCases`, `unscoredCases`, `passRate`, `avgQualityScore`
  - `EvalResultEntity.java`, `EvalResultView.java` — add `qualityScore`, `assertionTotal`, `assertionPassed`
  - `CreateEvalRunRequest.java` — add optional `Boolean ruleEvalEnabled` (defaults to `true`, backward-compatible constructors)
  - `EvalCaseWorker.java` — invoke `EvaluationOrchestrator` after `EXEC_SUCCEEDED`, update `eval_result` scoring fields, emit `SpanKind.EVALUATOR` span
  - `EvalRunExecutor.java` — aggregate scoring KPIs (`scoredCases`, `passedCases`, `scoreFailedCases`, `unscoredCases`, `passRate`, `avgQualityScore`) in `computeAggregates` & `applyAggregates`
  - `EvalRunService.java` — freeze `assertionsJson`/`expectedDocIdsJson`/`ruleEvalEnabled`, filter results by `scoreConclusion`, expose `listScores`/`getScoreBreakdown`, cascade-delete `eval_score` & dependent diffs in `deleteRun`
  - `EvalRunController.java` — add `scoreConclusion` param to `GET /api/runs/{id}/results`, add `GET /api/runs/{id}/results/{resultId}/scores` & `GET /api/runs/{id}/score-breakdown`
- `java/io/tracedelta/report/`
  - `DiffProperties.java` — `@ConfigurationProperties("tracedelta.diff")` with default 5D thresholds
  - `DiffThresholds.java` — resolved threshold record (request overrides merged over `DiffProperties`)
  - `DiffAlignmentStatus.java` — enum (`ALIGNED`, `BASE_ONLY`, `CANDIDATE_ONLY`)
  - `RegressionDimension.java` — enum (`FUNCTIONAL`, `QUALITY`, `PERFORMANCE`, `COST`, `RELIABILITY`)
  - `DiagnosticClue.java` & `CaseDiagnostics.java` — structured rule-based Span/Score/Output diagnostic clue records
  - `SpanDiagnosticAnalyzer.java` — deterministic analyzer comparing Base vs Candidate spans, scores, attempts & outputs
  - `EvaluatorDeltaView.java` — Base vs Candidate per-evaluator pass-rate delta view
  - `EvalDiffReportEntity.java` & `EvalDiffReportMapper.java` — persistence for `eval_diff_report`
  - `EvalDiffCaseEntity.java` & `EvalDiffCaseMapper.java` — persistence & filtered queries for `eval_diff_case`
  - `RegressionDiffEngine.java` — computes case alignment, `case_hash` fairness, 5D flags, Run-level & per-evaluator deltas, and invokes `SpanDiagnosticAnalyzer`
  - `CreateDiffRequest.java`, `DiffReportSummaryView.java`, `DiffReportDetailView.java`, `DiffCaseView.java` — REST DTOs
  - `DiffService.java` — validates terminal runs, computes & persists diff transactionally, queries/filters cases, deletes diff reports
  - `DiffController.java` — `/api/diffs` REST endpoints (`POST`, `GET`, `GET /{id}`, `GET /{id}/cases`, `DELETE /{id}`)

### Frontend (`frontend/src/...`)
- `api/run.ts` — extend `EvalRunSummary`/`EvalRunDetail`/`EvalResultItem`/`CreateEvalRunPayload`, add `EvalScoreItem`, `EvaluatorBreakdownItem`, `listResultScoresApi`, `getRunScoreBreakdownApi`
- `api/diff.ts` — TypeScript interfaces & Axios calls for `/api/diffs`
- `utils/runFormat.ts` — add score conclusion labels/tones, quality score & delta formatters, 5D dimension labels
- `stores/consoleData.ts` — add `diffs` cache & `getCachedDiffName`
- `views/RunsView.vue` — add `ruleEvalEnabled` switch in Create Run modal and pass-rate/quality column in Runs table
- `views/RunDetailView.vue` — add pass-rate/quality KPIs, per-evaluator breakdown strip, `scoreConclusion` filter & table badges, Case Inspector "评分明细" tab, and "发起回归对比" button
- `views/DiffsView.vue` — persisted Regression Diff list + Create Diff modal (Base/Candidate run pickers + collapsible 5D threshold inputs)
- `views/DiffDetailView.vue` — five-dimensional Regression Diff report page: fairness warning banner, Run-level delta KPIs, clickable 5D regression cards, per-evaluator delta table, filtered case diff table, and Case Diff Inspector drawer with deterministic Span clues & one-click Base/Candidate Trace waterfall jumps
- `router/index.ts` & `layouts/MainLayout.vue` — add `/diffs` nav item (`git-compare`), `/diffs/:id` route, and breadcrumb
- `DESIGN.md`, `PRODUCT.md`, `AGENTS.md` — sync implemented scope to M1 + M2 + M3 + M4

---

### Task 1: Schema Migration (`V6`), `CaseSnapshot` Extension, Evaluator/Diff Entities & Mappers

**Files:**
- Modify: `backend/src/main/resources/application.yml`
- Modify: `backend/src/test/resources/application-test.yml`
- Modify: `backend/src/main/java/io/tracedelta/target/CaseSnapshot.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalRunEntity.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalResultEntity.java`
- Create: `backend/src/main/resources/db/migration/V6__init_evaluator_and_diff.sql`
- Create: `backend/src/main/java/io/tracedelta/evaluator/EvaluationConfigSnapshot.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/EvalScoreEntity.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/EvaluatorBreakdownRow.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/EvalScoreMapper.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffProperties.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffAlignmentStatus.java`
- Create: `backend/src/main/java/io/tracedelta/report/RegressionDimension.java`
- Create: `backend/src/main/java/io/tracedelta/report/EvalDiffReportEntity.java`
- Create: `backend/src/main/java/io/tracedelta/report/EvalDiffReportMapper.java`
- Create: `backend/src/main/java/io/tracedelta/report/EvalDiffCaseEntity.java`
- Create: `backend/src/main/java/io/tracedelta/report/EvalDiffCaseMapper.java`
- Test: `backend/src/test/java/io/tracedelta/evaluator/EvaluatorAndDiffPersistenceTest.java`

**Interfaces:**
- Consumes: Flyway `V1`–`V5`, `EvalRunMapper`, `EvalResultMapper`, `ObjectMapper`.
- Produces:
  - `CaseSnapshot(String caseKey, String caseHash, String inputJson, String messagesJson, String referenceAnswer, String assertionsJson, String expectedDocIdsJson)` plus legacy 5-arg constructor and `@JsonIgnoreProperties(ignoreUnknown = true)`
  - `EvaluationConfigSnapshot(boolean ruleEvalEnabled)`
  - `EvalScoreMapper`: `List<EvalScoreEntity> findByResultIdOrdered(@Param("evalResultId") Long evalResultId)`, `List<EvalScoreEntity> findByRunIdOrdered(@Param("runId") Long runId)`, `int deleteByResultId(@Param("evalResultId") Long evalResultId)`, `int deleteByRunId(@Param("runId") Long runId)`, `List<EvaluatorBreakdownRow> aggregateByEvaluatorType(@Param("runId") Long runId)`
  - `EvalDiffReportMapper`: `List<Long> findIdsByRunId(@Param("runId") Long runId)`, `int deleteByRunId(@Param("runId") Long runId)`
  - `EvalDiffCaseMapper`: `int deleteByDiffId(@Param("diffId") Long diffId)`, `int deleteByRunId(@Param("runId") Long runId)`
  - `DiffProperties`: `@ConfigurationProperties("tracedelta.diff")` (`qualityDropThreshold=0.20`, `latencyRatioThreshold=1.50`, `latencyMinDeltaMs=100`, `tokenRatioThreshold=1.30`, `tokenMinDelta=20`, `costRatioThreshold=1.30`, `costMinDeltaUsd=0.0001`)

- [x] **Step 1: Write failing test `EvaluatorAndDiffPersistenceTest.java`**

```java
@SpringBootTest
@ActiveProfiles("test")
class EvaluatorAndDiffPersistenceTest {
    @Autowired private EvalScoreMapper evalScoreMapper;
    @Autowired private EvalDiffReportMapper diffReportMapper;
    @Autowired private EvalDiffCaseMapper diffCaseMapper;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void deserializesLegacyFiveFieldCaseSnapshotWithoutAssertions() throws Exception {
        String legacyJson = """
                {"caseKey":"c1","caseHash":"abc","inputJson":"{\\"question\\":\\"hi\\"}","messagesJson":null,"referenceAnswer":"ok"}
                """;
        CaseSnapshot snap = objectMapper.readValue(legacyJson, CaseSnapshot.class);
        assertThat(snap.caseKey()).isEqualTo("c1");
        assertThat(snap.assertionsJson()).isNull();
        assertThat(snap.expectedDocIdsJson()).isNull();
    }

    @Test
    void insertsAggregatesAndDeletesEvalScoresByResultAndRun() {
        // Insert 3 eval_score rows across 2 evaluator types (json_valid: 1/2 passed, contains: 1/1 passed)
        // Assert aggregateByEvaluatorType returns exact counts and avg scores
        // Assert duplicate (eval_result_id, evaluator_type, assertion_index) throws DataIntegrityViolationException
        // Assert deleteByRunId cleans up only target run
    }

    @Test
    void insertsQueriesAndDeletesDiffReportAndCasesByRunId() {
        // Insert EvalDiffReportEntity + EvalDiffCaseEntity rows
        // Assert findIdsByRunId finds report when run is base or candidate
        // Assert deleteByRunId removes dependent diff cases and report
    }
}
```

- [x] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test -Dtest=EvaluatorAndDiffPersistenceTest`
Expected: FAIL (compilation error — new classes & V6 migration not yet created).

- [x] **Step 3: Implement `V6__init_evaluator_and_diff.sql`, properties, `CaseSnapshot` extension, entities, and mappers**

Key schema details in `V6__init_evaluator_and_diff.sql`:
- `ALTER TABLE eval_run ADD COLUMN rule_eval_enabled BOOLEAN NOT NULL DEFAULT TRUE;`
- `ALTER TABLE eval_run ADD COLUMN evaluator_config_snapshot_json TEXT;`
- `ALTER TABLE eval_run ADD COLUMN scored_cases INT NOT NULL DEFAULT 0;`
- `ALTER TABLE eval_run ADD COLUMN passed_cases INT NOT NULL DEFAULT 0;`
- `ALTER TABLE eval_run ADD COLUMN score_failed_cases INT NOT NULL DEFAULT 0;`
- `ALTER TABLE eval_run ADD COLUMN unscored_cases INT NOT NULL DEFAULT 0;`
- `ALTER TABLE eval_run ADD COLUMN pass_rate DECIMAL(6, 4) NULL;`
- `ALTER TABLE eval_run ADD COLUMN avg_quality_score DECIMAL(6, 4) NULL;`
- `ALTER TABLE eval_result ADD COLUMN quality_score DECIMAL(6, 4) NULL;`
- `ALTER TABLE eval_result ADD COLUMN assertion_total INT NOT NULL DEFAULT 0;`
- `ALTER TABLE eval_result ADD COLUMN assertion_passed INT NOT NULL DEFAULT 0;`
- `CREATE INDEX idx_eval_result_run_conclusion ON eval_result (run_id, score_conclusion);`
- `CREATE TABLE eval_score (...)` with `CONSTRAINT uk_eval_score_result_item UNIQUE (eval_result_id, evaluator_type, assertion_index)` and indexes on `(run_id)`, `(eval_result_id)`, `(run_id, evaluator_type, passed)`.
- `CREATE TABLE eval_diff_report (...)` with indexes on `(created_at)` and `(base_run_id, candidate_run_id)`.
- `CREATE TABLE eval_diff_case (...)` with `CONSTRAINT uk_eval_diff_case UNIQUE (diff_id, case_key)` and index on `(diff_id, any_regressed)`.
- Use standard SQL (`SUM(CASE WHEN passed = TRUE THEN 1 ELSE 0 END)`) in `EvalScoreMapper.aggregateByEvaluatorType` so both H2 and MySQL 8 execute identically.

- [x] **Step 4: Run tests to verify they pass**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test`
Expected: PASS (all existing M1–M3 tests + `EvaluatorAndDiffPersistenceTest`).

- [x] **Step 5: Commit and push**

```bash
git add docs/superpowers/plans/2026-11-29-m4-evaluator-diff.md backend/src/
git commit -m "feat(evaluator): add M4 plan, V6 eval_score/diff schema, entities, and mappers / 新增 M4 实现计划、V6 评分与回归对比表结构、实体及 Mapper"
git push -u origin feat/m4-evaluator-diff
```

---

### Task 2: Pluggable Rule Evaluators (`RuleAssertionEvaluator` Strategy Pattern & Registry)

**Files:**
- Create: `backend/src/main/java/io/tracedelta/evaluator/RuleEvalContext.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/RuleEvalOutcome.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/RuleAssertionEvaluator.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/RuleEvaluatorRegistry.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/JsonValidEvaluator.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/ContainsEvaluator.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/NotContainsEvaluator.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/ExactMatchEvaluator.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/RegexEvaluator.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/JsonPathEqualsEvaluator.java`
- Test: `backend/src/test/java/io/tracedelta/evaluator/RuleEvaluatorsTest.java`

**Interfaces:**
- Consumes: `CaseAssertion`, `CaseSnapshot`, `JsonPathExtractor`, `ObjectMapper`.
- Produces:
  - `RuleEvalContext(CaseSnapshot caseSnapshot, String outputText, CaseAssertion assertion, int assertionIndex)`
  - `RuleEvalOutcome(BigDecimal score, boolean passed, String reason, Map<String, Object> detail)` with static helpers `RuleEvalOutcome.pass(String reason, Map<String, Object> detail)` (`1.0000`) and `RuleEvalOutcome.fail(String reason, Map<String, Object> detail)` (`0.0000`)
  - `RuleAssertionEvaluator`: `String type()`, `RuleEvalOutcome evaluate(RuleEvalContext context)`
  - `RuleEvaluatorRegistry`: `Optional<RuleAssertionEvaluator> find(String type)` (case-insensitive trimmed lookup), `Set<String> supportedTypes()`
  - 6 built-in types: `json_valid`, `contains`, `not_contains`, `exact_match`, `regex`, `json_path_equals`

- [x] **Step 1: Write failing unit tests `RuleEvaluatorsTest.java`**

Test cases to pin:
1. `json_valid`: passes valid JSON object/array; rejects truncated JSON `{"answer": "` (as generated by `mock-sloppy`); rejects trailing tokens `{"a":1} extra`; enforces `params.rootType = "object"` / `"array"`.
2. `contains`: passes matching substring; supports `params.caseSensitive = false`; supports `expected` array with `params.mode = "all"` (default) and `"any"`; fails cleanly when `outputText` is null or `expected` is missing.
3. `not_contains`: passes when forbidden keyword absent; fails when present (single string or array, respects `caseSensitive`).
4. `exact_match`: compares against `expected`; falls back to `caseSnapshot.referenceAnswer()` when `expected` is null; supports `params.trim` (default `true`), `params.caseSensitive` (default `true`), `params.normalizeWhitespace` (default `false`).
5. `regex`: matches substring by default and full string when `params.fullMatch = true`; supports `params.caseSensitive = false`; invalid regex `[unclosed` returns `passed=false, score=0` without throwing; catastrophic backtracking regex `(a+)+$` on `"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!"` aborts quickly via bounded step `CharSequence` and returns `passed=false` with timeout/step-limit reason instead of hanging.
6. `json_path_equals`: extracts `params.path` (e.g. `$.data.status`) via `JsonPathExtractor` and matches `expected`; fails cleanly on invalid JSON or missing path without throwing.
7. `RuleEvaluatorRegistry`: resolves all 6 types case-insensitively and returns `Optional.empty()` for unknown types like `tool_call`.

- [x] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test -Dtest=RuleEvaluatorsTest`
Expected: FAIL (compilation error).

- [x] **Step 3: Implement evaluator interfaces, registry, and 6 rule evaluators**

Implementation notes:
- `JsonValidEvaluator`: use `objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(output)` so `{"a":1} trailing` fails reliably.
- `RegexEvaluator`: wrap `outputText` in a lightweight `BoundedCharSequence` that counts `charAt()` accesses and throws an internal `RegexStepLimitExceeded` after e.g. `200_000` operations, caught and returned as `RuleEvalOutcome.fail("Regex step limit exceeded (possible catastrophic backtracking)", ...)`.
- `JsonPathEqualsEvaluator`: delegate JSONPath extraction to existing `JsonPathExtractor` so HTTP target and rule evaluator share one battle-tested JSONPath engine.

- [x] **Step 4: Run tests to verify they pass**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test -Dtest=RuleEvaluatorsTest`
Expected: PASS.

- [x] **Step 5: Commit and push**

```bash
git add backend/src/
git commit -m "feat(evaluator): implement pluggable RuleAssertionEvaluator registry and 6 built-in rule evaluators / 实现可插拔规则评分器注册表与 6 种内置规则断言评分器"
git push origin feat/m4-evaluator-diff
```

---

### Task 3: Scoring Orchestration, Runner Integration, `EVALUATOR` Span & Scoring REST APIs

**Files:**
- Create: `backend/src/main/java/io/tracedelta/evaluator/CaseScoreSummary.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/EvalScoreView.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/EvaluatorBreakdownView.java`
- Create: `backend/src/main/java/io/tracedelta/evaluator/EvaluationOrchestrator.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/CreateEvalRunRequest.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalRunSummaryView.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalRunDetailView.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalResultView.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalCaseWorker.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalRunExecutor.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalRunService.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalRunController.java`
- Test: `backend/src/test/java/io/tracedelta/evaluator/EvalScoringIntegrationTest.java`

**Interfaces:**
- Consumes: `RuleEvaluatorRegistry`, `EvalScoreMapper`, `EvalResultMapper`, `EvalRunMapper`, `TraceSpanWriter`, `TransactionTemplate`.
- Produces:
  - `EvaluationOrchestrator.evaluateAndPersist(EvalRunEntity run, EvalResultEntity result, CaseSnapshot snapshot)` → `CaseScoreSummary`
  - `EvalScoreView`: `(Long id, Long runId, Long evalResultId, String caseKey, String evaluatorType, String evaluatorName, Integer assertionIndex, BigDecimal score, Boolean passed, String reason, String detailJson, LocalDateTime createdAt)`
  - `EvaluatorBreakdownView`: `(String evaluatorType, long totalCount, long passedCount, long failedCount, BigDecimal passRate, BigDecimal avgScore)`
  - REST endpoints:
    - `GET /api/runs/{id}/results?status=&scoreConclusion=&q=`
    - `GET /api/runs/{id}/results/{resultId}/scores` → `ApiResponse<List<EvalScoreView>>`
    - `GET /api/runs/{id}/score-breakdown` → `ApiResponse<List<EvaluatorBreakdownView>>`

- [x] **Step 1: Write failing integration test `EvalScoringIntegrationTest.java`**

Test cases to pin (SpringBootTest + MockMvc + H2 + deterministic Mock providers):
1. Multi-assertion case on `mock-good` vs `mock-sloppy`:
   - Dataset with 10 cases, each having 2 assertions (`json_valid` + `contains`).
   - Run with `mock-good`: all cases `EXEC_SUCCEEDED`, `scoreConclusion=PASSED`, `qualityScore=1.0000`, `run.status=COMPLETED`, `run.passRate=1.0000`, `run.avgQualityScore=1.0000`, `GET /api/runs/{id}/score-breakdown` shows `json_valid=1.0` & `contains=1.0`, and `TraceSpan` includes `SpanKind.EVALUATOR` under `CASE_ROOT`.
   - Run with `mock-sloppy`: some cases output truncated JSON `{"answer": "` → those cases stay `EXEC_SUCCEEDED` with `scoreConclusion=FAILED` (`qualityScore=0.0000` or `0.5000` if one assertion passed), **`run.status` is STILL `COMPLETED`** (not `PARTIAL_FAILED`!), `run.passRate < 1.0`, `GET /api/runs/{id}/results?scoreConclusion=FAILED` returns only failed-score cases, and `GET /api/runs/{id}/results/{resultId}/scores` returns per-assertion rows.
2. Partial-pass quality score vs AND pass semantics:
   - Case with 2 assertions where 1 passes and 1 fails → `scoreConclusion=FAILED`, `qualityScore=0.5000`, `assertionTotal=2`, `assertionPassed=1`.
3. `ruleEvalEnabled=false` and 0-assertion dataset:
   - Cases finish `EXEC_SUCCEEDED` with `scoreConclusion=UNSCORED`, `qualityScore=null`, `run.scoredCases=0`, `run.unscoredCases=N`, `run.passRate=null`, `run.avgQualityScore=null`.
4. Unknown assertion type (`tool_call`):
   - Case stays `EXEC_SUCCEEDED`, records `eval_score` with `passed=false, score=0.0000, reason="Unsupported evaluator type: tool_call"`, `scoreConclusion=FAILED`.
5. Cascade delete:
   - `DELETE /api/runs/{id}` removes associated `eval_score` rows cleanly.

- [x] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test -Dtest=EvalScoringIntegrationTest`
Expected: FAIL.

- [x] **Step 3: Implement `EvaluationOrchestrator` and wire into `EvalCaseWorker`, `EvalRunExecutor`, `EvalRunService`, and `EvalRunController`**

Key rules:
- `EvaluationOrchestrator.evaluateAndPersist`:
  - If `!Boolean.TRUE.equals(run.getRuleEvalEnabled())` → return `CaseScoreSummary.unscored()`.
  - Parse `snapshot.assertionsJson()` into `List<CaseAssertion>` (null/blank/empty → `CaseScoreSummary.unscored()`).
  - Evaluate every assertion in index order (`0..n-1`); unknown type produces `RuleEvalOutcome.fail("Unsupported evaluator type: " + type, ...)`.
  - Compute `passed = allPassed` (AND), `qualityScore = sum(score) / n` (scale 4, `HALF_UP`).
  - Inside `transactionTemplate`: `evalScoreMapper.deleteByResultId(result.getId())`, insert all `EvalScoreEntity` rows, return `CaseScoreSummary`.
- `EvalCaseWorker`:
  - Immediately after `response.errorType() == LlmErrorType.NONE`, run `EvaluationOrchestrator.evaluateAndPersist`, attach `scoreConclusion`, `qualityScore`, `assertionTotal`, `assertionPassed` to `result` before persisting `markResultSucceeded`, and submit an `EVALUATOR` span (`spanName = "eval.score.rules"`, `parentSpanId = caseRootSpanId`, attributes: `tracedelta.score.conclusion`, `tracedelta.score.quality`, `tracedelta.score.passed_count`, `tracedelta.score.total_count`, `tracedelta.score.first_failed_type`, `tracedelta.score.first_failed_reason`).
- `EvalRunExecutor.computeAggregates`:
  - Count `passedCases`, `scoreFailedCases`, `unscoredCases` (only among `EXEC_SUCCEEDED` rows), `scoredCases = passedCases + scoreFailedCases`.
  - `passRate = scoredCases > 0 ? BigDecimal.valueOf(passedCases).divide(BigDecimal.valueOf(scoredCases), 4, HALF_UP) : null`.
  - `avgQualityScore = scoredCases > 0 ? sum(qualityScore) / scoredCases (scale 4, HALF_UP) : null`.
- `EvalRunService.deleteRun`:
  - Add `evalScoreMapper.deleteByRunId(runId)` inside the existing transaction.

- [x] **Step 4: Run full backend test suite**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test`
Expected: PASS (all existing M1–M3 tests + M4 Tasks 1–3 tests).

- [x] **Step 5: Commit and push**

```bash
git add backend/src/
git commit -m "feat(evaluator): wire rule scoring into EvalCaseWorker, run aggregates, EVALUATOR spans, and scoring APIs / 接入规则评分编排、任务聚合指标、EVALUATOR 链路与评分查询接口"
git push origin feat/m4-evaluator-diff
```

---

### Task 4: Five-Dimensional Regression Diff Engine, `case_hash` Fairness Check & `SpanDiagnosticAnalyzer`

**Files:**
- Create: `backend/src/main/java/io/tracedelta/report/DiffThresholds.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiagnosticClue.java`
- Create: `backend/src/main/java/io/tracedelta/report/CaseDiagnostics.java`
- Create: `backend/src/main/java/io/tracedelta/report/EvaluatorDeltaView.java`
- Create: `backend/src/main/java/io/tracedelta/report/SpanDiagnosticAnalyzer.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffComputationResult.java`
- Create: `backend/src/main/java/io/tracedelta/report/RegressionDiffEngine.java`
- Test: `backend/src/test/java/io/tracedelta/report/SpanDiagnosticAnalyzerTest.java`
- Test: `backend/src/test/java/io/tracedelta/report/RegressionDiffEngineTest.java`

**Interfaces:**
- Consumes: `DiffProperties`, `EvalRunEntity`, `EvalResultEntity`, `EvalScoreEntity`, `TraceSpanEntity`, `EvaluatorBreakdownRow`, `DiffAlignmentStatus`, `RegressionDimension`.
- Produces:
  - `DiffThresholds(BigDecimal qualityDropThreshold, BigDecimal latencyRatioThreshold, long latencyMinDeltaMs, BigDecimal tokenRatioThreshold, int tokenMinDelta, BigDecimal costRatioThreshold, BigDecimal costMinDeltaUsd)` with `static DiffThresholds merge(DiffThresholds overrides, DiffProperties defaults)`
  - `DiagnosticClue(String code, String severity, String dimension, String spanKind, String summary, Map<String, Object> evidence)`
  - `CaseDiagnostics(String primaryStep, List<DiagnosticClue> clues)`
  - `SpanDiagnosticAnalyzer.analyze(EvalRunEntity baseRun, EvalRunEntity candRun, EvalResultEntity baseRes, EvalResultEntity candRes, List<EvalScoreEntity> baseScores, List<EvalScoreEntity> candScores, List<TraceSpanEntity> baseSpans, List<TraceSpanEntity> candSpans, boolean fairComparison)` → `CaseDiagnostics`
  - `RegressionDiffEngine.compute(EvalRunEntity baseRun, EvalRunEntity candRun, List<EvalResultEntity> baseResults, List<EvalResultEntity> candResults, Map<Long, List<EvalScoreEntity>> baseScoresByResult, Map<Long, List<EvalScoreEntity>> candScoresByResult, Map<Long, List<TraceSpanEntity>> baseSpansByResult, Map<Long, List<TraceSpanEntity>> candSpansByResult, List<EvaluatorBreakdownRow> baseBreakdown, List<EvaluatorBreakdownRow> candBreakdown, DiffThresholds thresholds)` → `DiffComputationResult`

- [ ] **Step 1: Write failing unit tests `SpanDiagnosticAnalyzerTest.java` and `RegressionDiffEngineTest.java`**

`SpanDiagnosticAnalyzerTest` cases to pin:
1. Identifies `FIRST_FAILED_ASSERTION` prioritizing assertions that passed in Base and failed in Candidate (`json_valid`), setting `primaryStep = "EVALUATOR"` when no execution error occurred.
2. Identifies `SPAN_LATENCY_DELTA` for the span kind with the largest positive duration jump (`LLM_CALL: 40ms -> 380ms, 9.5x`), setting `primaryStep = "LLM_CALL"`.
3. Identifies `EXEC_ERROR` when Candidate `LLM_CALL`/`HTTP_CALL` span has `status=ERROR` (`TIMEOUT`), plus retry count amplification.
4. Identifies `TOKEN_GROWTH` and `OUTPUT_LENGTH_DELTA` (both expansion and truncation).
5. Emits `CASE_HASH_CHANGED` clue when `fairComparison == false` and `TRACE_INCOMPLETE` clue when either Run has `traceIncomplete == true`.

`RegressionDiffEngineTest` cases to pin:
1. **Functional regression & improvement**: `PASSED -> FAILED` increments `functionalRegressed`; `FAILED -> PASSED` increments `functionalImproved`; `PASSED -> EXEC_FAILED(UNSCORED)` triggers `reliabilityRegressed` and NOT `functionalRegressed`.
2. **Quality regression & improvement**: score drop `1.00 -> 0.50` (`delta = -0.50 <= -0.20`) triggers `qualityRegressed`; `1.00 -> 0.90` does NOT trigger with default `0.20` threshold.
3. **Performance regression + zero-base & noise-floor safety**: `base=100ms, cand=260ms` triggers (`2.6x >= 1.5x` and `+160ms >= 100ms`); `base=2ms, cand=5ms` does NOT trigger (noise suppressed by `latencyMinDeltaMs=100`); `base=0ms, cand=250ms` triggers safely without `ArithmeticException` (`latencyRatio=null`).
4. **Cost regression (Token OR USD) + zero-base safety**: `baseTokens=100, candTokens=160` triggers (`1.6x >= 1.3x` and `+60 >= 20`) even when USD cost is `0`; `baseCost=0.0010, candCost=0.0018` triggers; `baseCost=0, candCost=0` does NOT throw.
5. **Reliability regression**: `EXEC_SUCCEEDED -> EXEC_FAILED` / `SKIPPED` triggers `reliabilityRegressed`; `EXEC_FAILED -> EXEC_SUCCEEDED` triggers `reliabilityImproved`.
6. **Alignment & Fairness**: `BASE_ONLY` and `CANDIDATE_ONLY` are separated and excluded from regression counts; `ALIGNED` with mismatched `caseHash` sets `fairComparison=false`, increments `unfairCases`, while still computing deltas & diagnostics.
7. **Per-evaluator breakdown delta**: merges Base and Candidate `EvaluatorBreakdownRow` lists cleanly even when an evaluator type exists only on one side.

- [ ] **Step 2: Run tests to verify they fail**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test -Dtest=SpanDiagnosticAnalyzerTest,RegressionDiffEngineTest`
Expected: FAIL.

- [ ] **Step 3: Implement `DiffThresholds`, `SpanDiagnosticAnalyzer`, and `RegressionDiffEngine`**

Key design notes:
- Keep `SpanDiagnosticAnalyzer` and `RegressionDiffEngine` pure Spring `@Component` services with zero DB dependencies — fast to unit-test in milliseconds and crystal-clear to explain in interviews.
- In `SpanDiagnosticAnalyzer`, compare leaf operational spans (`PROMPT_RENDER`, `TEMPLATE_RENDER`, `LLM_CALL`, `HTTP_CALL`, `RETRIEVAL`, `EVALUATOR`) from the latest attempt (or sum across attempts if retries occurred, noting retry count separately). Sort clues deterministically by severity (`HIGH` → `MEDIUM` → `INFO`) then stable code order.

- [ ] **Step 4: Run tests to verify they pass**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test -Dtest=SpanDiagnosticAnalyzerTest,RegressionDiffEngineTest`
Expected: PASS.

- [ ] **Step 5: Commit and push**

```bash
git add backend/src/
git commit -m "feat(report): implement 5D RegressionDiffEngine, case_hash fairness check, and rule-based SpanDiagnosticAnalyzer / 实现五维回归对比引擎、case_hash 公平性校验与规则化 Span 诊断分析器"
git push origin feat/m4-evaluator-diff
```

---

### Task 5: Persisted Diff Service, `/api/diffs` REST API & Cascade Cleanup

**Files:**
- Create: `backend/src/main/java/io/tracedelta/report/CreateDiffRequest.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffReportSummaryView.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffReportDetailView.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffCaseView.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffService.java`
- Create: `backend/src/main/java/io/tracedelta/report/DiffController.java`
- Modify: `backend/src/main/java/io/tracedelta/runner/EvalRunService.java`
- Test: `backend/src/test/java/io/tracedelta/report/DiffControllerIntegrationTest.java`

**Interfaces:**
- Consumes: `RegressionDiffEngine`, `EvalRunMapper`, `EvalResultMapper`, `EvalScoreMapper`, `TraceSpanMapper`, `EvalDiffReportMapper`, `EvalDiffCaseMapper`, `DiffProperties`, `TransactionTemplate`.
- Produces:
  - `POST /api/diffs` → `ApiResponse<DiffReportDetailView>`
  - `GET /api/diffs` → `ApiResponse<List<DiffReportSummaryView>>`
  - `GET /api/diffs/{id}` → `ApiResponse<DiffReportDetailView>`
  - `GET /api/diffs/{id}/cases?dimension=&onlyRegressed=&alignment=&fairOnly=&q=` → `ApiResponse<List<DiffCaseView>>`
  - `DELETE /api/diffs/{id}` → `ApiResponse<Void>`

- [ ] **Step 1: Write failing integration test `DiffControllerIntegrationTest.java`**

Test cases to pin (SpringBootTest + MockMvc + H2 + JWT auth):
1. End-to-end controlled regression test (`mock-good` vs `mock-sloppy` on same dataset v1):
   - Creates both runs, waits for completion, calls `POST /api/diffs`.
   - Verifies `alignedCases == N`, `unfairCases == 0`, `functionalRegressions > 0`, `qualityRegressions > 0`, `evaluatorDeltas` contains `json_valid` drop, `GET /api/diffs/{id}/cases?dimension=FUNCTIONAL&onlyRegressed=true` returns regressed cases with `diagnostics.clues` containing `FIRST_FAILED_ASSERTION` and non-null `baseTraceId`/`candidateTraceId`.
2. Performance regression test (`mock-good` fast vs `mock-slow` with custom `latencyMinDeltaMs=50`):
   - Verifies `performanceRegressions == N` and `diagnostics.primaryStep == "LLM_CALL"`.
3. Fairness check (`case_hash` changed between dataset v1 and v2 + added/removed `case_key`):
   - Run A on dataset v1 (`c1`, `c2`), Run B on dataset v2 (`c1` modified reference/assertions, `c3` new).
   - Verifies `alignedCases == 1`, `unfairCases == 1`, `baseOnlyCases == 1`, `candidateOnlyCases == 1`, `c1` has `fairComparison == false` and `CASE_HASH_CHANGED` clue.
4. Guardrails:
   - `baseRunId == candidateRunId` → `400 VALIDATION_ERROR`.
   - Comparing a `PENDING`/`RUNNING` run → `409 INVALID_STATE`.
   - Non-existent run ID → `404 NOT_FOUND`.
5. Delete Diff & Cascade Delete Run:
   - `DELETE /api/diffs/{id}` deletes report + cases cleanly.
   - `DELETE /api/runs/{baseRunId}` also removes dependent `eval_diff_report` and `eval_diff_case` rows transactionally.

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test -Dtest=DiffControllerIntegrationTest`
Expected: FAIL.

- [ ] **Step 3: Implement `DiffService`, `DiffController`, DTOs, and update `EvalRunService.deleteRun`**

Key implementation details:
- In `DiffService.createDiff`: load Base & Candidate runs, validate both exist, differ, and `EvalRunStatus.valueOf(status).isTerminal()`. Load results, scores (grouped by `evalResultId`), spans (grouped by `evalResultId`), and evaluator breakdown rows in 2–4 bulk queries (no N+1!). Run `RegressionDiffEngine.compute(...)`, persist `EvalDiffReportEntity` + all `EvalDiffCaseEntity` rows inside `transactionTemplate`.
- In `EvalRunService.deleteRun(runId)`: inside the existing transaction, call `diffCaseMapper.deleteByRunId(runId)` and `diffReportMapper.deleteByRunId(runId)` alongside `evalScoreMapper.deleteByRunId(runId)` and `traceSpanMapper.deleteByRunId(runId)`.

- [ ] **Step 4: Run full backend test suite**

Run: `JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test`
Expected: PASS (100% of backend tests).

- [ ] **Step 5: Commit and push**

```bash
git add backend/src/
git commit -m "feat(report): expose /api/diffs REST endpoints, persisted diff service, and run cascade cleanup / 暴露回归对比 REST 接口、持久化对比服务与任务级联清理"
git push origin feat/m4-evaluator-diff
```

---

### Task 6: Frontend Scoring Details, Five-Dimensional Regression Diff Console & Docs Sync

**Files:**
- Modify: `frontend/src/api/run.ts`
- Create: `frontend/src/api/diff.ts`
- Modify: `frontend/src/utils/runFormat.ts`
- Modify: `frontend/src/stores/consoleData.ts`
- Modify: `frontend/src/views/RunsView.vue`
- Modify: `frontend/src/views/RunDetailView.vue`
- Create: `frontend/src/views/DiffsView.vue`
- Create: `frontend/src/views/DiffDetailView.vue`
- Modify: `frontend/src/router/index.ts`
- Modify: `frontend/src/layouts/MainLayout.vue`
- Modify: `DESIGN.md`
- Modify: `PRODUCT.md`
- Modify: `AGENTS.md`

**Interfaces:**
- Consumes:
  - M4 Scoring APIs: `GET /api/runs/{id}/results?scoreConclusion=`, `GET /api/runs/{id}/results/{resultId}/scores`, `GET /api/runs/{id}/score-breakdown`
  - M4 Diff APIs: `POST /api/diffs`, `GET /api/diffs`, `GET /api/diffs/{id}`, `GET /api/diffs/{id}/cases`, `DELETE /api/diffs/{id}`
  - M3 Trace route: `/traces/:traceId`
- Produces:
  - Navigation item「回归对比」(`/diffs`, icon `git-compare`) and nested breadcrumb for `/diffs/:id`
  - Scoring details UI in `RunsView` & `RunDetailView` (including Case Inspector「评分明细」tab)
  - Full `DiffsView` & `DiffDetailView` adhering strictly to `DESIGN.md` Monochrome Precision Console (Light/Dark/System, WCAG AA, `tabular-nums`, keyboard accessible, no fake M5 controls)

- [ ] **Step 1: Add TypeScript API clients, formatters, and store helpers**
  - Update `frontend/src/api/run.ts` with `ruleEvalEnabled`, `scoredCases`, `passedCases`, `scoreFailedCases`, `unscoredCases`, `passRate`, `avgQualityScore`, `qualityScore`, `assertionTotal`, `assertionPassed`, `listResultScoresApi`, `getRunScoreBreakdownApi`.
  - Create `frontend/src/api/diff.ts` with full TypeScript types for `DiffReportSummary`, `DiffReportDetail`, `DiffCaseItem`, `DiagnosticClue`, `CreateDiffPayload` and CRUD functions.
  - Extend `frontend/src/utils/runFormat.ts` with score conclusion badge helpers, percentage/delta formatters, and 5D dimension display metadata.
  - Extend `frontend/src/stores/consoleData.ts` with `diffs` list cache and `getCachedDiffName(id)`.

- [ ] **Step 2: Enhance `RunsView.vue` and `RunDetailView.vue` with rule scoring**
  - `RunsView.vue`: add `ruleEvalEnabled` checkbox/switch (default `true`) in Create Run modal; show real pass rate + avg quality score in runs table (`— / 未评分` when `scoredCases === 0`).
  - `RunDetailView.vue`:
    - Add scoring KPI cards (通过率、平均质量分) and collapsible/compact per-evaluator breakdown bar (`GET /api/runs/:id/score-breakdown`).
    - Add「发起回归对比」action button (when terminal) navigating to `/diffs?baseRunId=<id>`.
    - Add `scoreConclusion` filter selector and 评分结论 + 质量分 columns in results table.
    - Add「评分明细」tab inside Case Inspector drawer (alongside Trace 瀑布图 & 尝试时间线), showing every `EvalScore` item (`evaluatorType`, `passed`, `score`, `reason`, expandable `detailJson`).

- [ ] **Step 3: Build `DiffsView.vue`, `DiffDetailView.vue`, and wire routes/navigation**
  - `DiffsView.vue`:
    - Compact table of persisted diff reports with 5D regression count pills, overall pass-rate/quality deltas, fairness badge (`含 N 条非公平`), view & delete (confirm) actions.
    - Create Diff modal (supports `?baseRunId=` query prefill): Base & Candidate terminal run selectors (showing dataset version, model/target, pass rate; prevents same-run selection) + collapsible「五维阈值配置」.
  - `DiffDetailView.vue`:
    - Honest fairness warning banner when `unfairCases > 0` and alignment note when `baseOnlyCases > 0 || candidateOnlyCases > 0`.
    - Overall Run-level delta KPI strip (通过率、平均质量分、P95 延迟、总 Tokens/费用、执行失败率).
    - 5 clickable dimension summary cards (功能退化、质量退化、性能退化、成本退化、可靠性退化) acting as quick filters.
    - Per-evaluator pass-rate delta table (`json_valid`, `contains`, `exact_match`, `regex`, etc., Base vs Candidate).
    - Case-level Diff table with filters (`dimension`, `onlyRegressed`, `alignment`, `fairOnly`, `q`), fairness tag, delta cells, primary diagnostic clue summary, and row click → Case Diff Inspector Drawer.
    - Case Diff Inspector Drawer: Base vs Candidate metrics comparison, structured deterministic Span diagnostic clues (`HIGH` / `MEDIUM` / `INFO`), and one-click buttons「查看基准 Trace」(`/traces/:baseTraceId`) &「查看候选 Trace」(`/traces/:candidateTraceId`).
  - Update `frontend/src/router/index.ts` and `frontend/src/layouts/MainLayout.vue`.

- [ ] **Step 4: Sync `DESIGN.md`, `PRODUCT.md`, and `AGENTS.md`**
  - Update `DESIGN.md` & `PRODUCT.md` to document M1 + M2 + M3 + M4 implemented scope (keeping M5 Quality Gate / L2 Rescore / RAG / LLM Judge clearly marked as upcoming).
  - Update `AGENTS.md` milestone status upon completion.

- [ ] **Step 5: Verify frontend build + full backend test suite**

Run:
```bash
npm --prefix frontend run build
JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" PATH="/opt/homebrew/opt/openjdk@21/bin:$PATH" /opt/homebrew/bin/mvn -f backend/pom.xml test
```
Expected: `vue-tsc --noEmit && vite build` succeeds with 0 TypeScript/Vite errors; `mvn test` passes 100%.

- [ ] **Step 6: Commit and push**

```bash
git add frontend/ DESIGN.md PRODUCT.md AGENTS.md docs/superpowers/plans/2026-11-29-m4-evaluator-diff.md
git commit -m "feat(frontend): add rule scoring breakdown, 5D Regression Diff console, and Trace replay links / 新增前端评分明细、五维回归对比报告页与链路回放跳转"
git push origin feat/m4-evaluator-diff
```
