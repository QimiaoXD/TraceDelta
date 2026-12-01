package io.tracedelta.runner;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.common.BizException;
import io.tracedelta.common.ErrorCode;
import io.tracedelta.dataset.DatasetCaseEntity;
import io.tracedelta.dataset.DatasetCaseMapper;
import io.tracedelta.dataset.DatasetEntity;
import io.tracedelta.dataset.DatasetMapper;
import io.tracedelta.dataset.DatasetVersionEntity;
import io.tracedelta.dataset.DatasetVersionMapper;
import io.tracedelta.evaluator.EvalScoreMapper;
import io.tracedelta.evaluator.EvalScoreView;
import io.tracedelta.evaluator.EvaluationConfigSnapshot;
import io.tracedelta.evaluator.EvaluatorBreakdownView;
import io.tracedelta.gate.GateResultMapper;
import io.tracedelta.gate.GateRuleEntity;
import io.tracedelta.gate.GateRuleMapper;
import io.tracedelta.gate.GateScope;
import io.tracedelta.provider.ProviderConfigEntity;
import io.tracedelta.provider.ProviderService;
import io.tracedelta.provider.ProviderType;
import io.tracedelta.rag.RagCorpusEntity;
import io.tracedelta.rag.RagCorpusService;
import io.tracedelta.rag.RagMetricsAggregator;
import io.tracedelta.rag.RagRetrievalService;
import io.tracedelta.rag.RagRunMetricsView;
import io.tracedelta.rag.RagTarget;
import io.tracedelta.rag.RetrievalMode;
import io.tracedelta.report.EvalDiffCaseMapper;
import io.tracedelta.report.EvalDiffReportMapper;
import io.tracedelta.target.CaseSnapshot;
import io.tracedelta.target.TargetConfigSnapshot;
import io.tracedelta.target.TargetRegistry;
import io.tracedelta.target.TargetType;
import io.tracedelta.target.http.HttpTargetEntity;
import io.tracedelta.target.http.HttpTargetService;
import io.tracedelta.trace.TraceIdGenerator;
import io.tracedelta.trace.TraceSpanMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EvalRunService {

    private final EvalRunMapper runMapper;
    private final EvalResultMapper resultMapper;
    private final EvalAttemptMapper attemptMapper;
    private final EvalUsageRecordMapper usageRecordMapper;
    private final TraceSpanMapper traceSpanMapper;
    private final EvalScoreMapper evalScoreMapper;
    private final EvalDiffCaseMapper diffCaseMapper;
    private final EvalDiffReportMapper diffReportMapper;
    private final GateRuleMapper gateRuleMapper;
    private final GateResultMapper gateResultMapper;
    private final DatasetMapper datasetMapper;
    private final DatasetVersionMapper versionMapper;
    private final DatasetCaseMapper caseMapper;
    private final ProviderService providerService;
    private final HttpTargetService httpTargetService;
    private final RagCorpusService ragCorpusService;
    private final RagMetricsAggregator ragMetricsAggregator;
    private final TargetRegistry targetRegistry;
    private final RunnerProperties properties;
    private final EvalRunExecutor runExecutor;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public EvalRunService(
            EvalRunMapper runMapper,
            EvalResultMapper resultMapper,
            EvalAttemptMapper attemptMapper,
            EvalUsageRecordMapper usageRecordMapper,
            TraceSpanMapper traceSpanMapper,
            EvalScoreMapper evalScoreMapper,
            EvalDiffCaseMapper diffCaseMapper,
            EvalDiffReportMapper diffReportMapper,
            GateRuleMapper gateRuleMapper,
            GateResultMapper gateResultMapper,
            DatasetMapper datasetMapper,
            DatasetVersionMapper versionMapper,
            DatasetCaseMapper caseMapper,
            ProviderService providerService,
            HttpTargetService httpTargetService,
            RagCorpusService ragCorpusService,
            RagMetricsAggregator ragMetricsAggregator,
            TargetRegistry targetRegistry,
            RunnerProperties properties,
            EvalRunExecutor runExecutor,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper) {
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.attemptMapper = attemptMapper;
        this.usageRecordMapper = usageRecordMapper;
        this.traceSpanMapper = traceSpanMapper;
        this.evalScoreMapper = evalScoreMapper;
        this.diffCaseMapper = diffCaseMapper;
        this.diffReportMapper = diffReportMapper;
        this.gateRuleMapper = gateRuleMapper;
        this.gateResultMapper = gateResultMapper;
        this.datasetMapper = datasetMapper;
        this.versionMapper = versionMapper;
        this.caseMapper = caseMapper;
        this.providerService = providerService;
        this.httpTargetService = httpTargetService;
        this.ragCorpusService = ragCorpusService;
        this.ragMetricsAggregator = ragMetricsAggregator;
        this.targetRegistry = targetRegistry;
        this.properties = properties;
        this.runExecutor = runExecutor;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    public EvalRunDetailView createAndStart(CreateEvalRunRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "请求不能为空");
        }
        DatasetEntity dataset = datasetMapper.selectById(request.datasetId());
        if (dataset == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据集不存在: " + request.datasetId());
        }
        DatasetVersionEntity version = versionMapper.selectOne(
                new LambdaQueryWrapper<DatasetVersionEntity>()
                        .eq(DatasetVersionEntity::getDatasetId, dataset.getId())
                        .eq(DatasetVersionEntity::getVersionNo, request.datasetVersionNo()));
        if (version == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据集版本不存在: v" + request.datasetVersionNo());
        }
        List<DatasetCaseEntity> cases = caseMapper.selectList(
                new LambdaQueryWrapper<DatasetCaseEntity>()
                        .eq(DatasetCaseEntity::getDatasetVersionId, version.getId())
                        .orderByAsc(DatasetCaseEntity::getId));
        if (cases.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "数据集版本不包含任何用例");
        }

        TargetType targetType = request.targetType() == null ? TargetType.PROMPT : request.targetType();
        targetRegistry.get(targetType);

        int concurrency = request.concurrency() == null ? properties.getDefaultConcurrency() : request.concurrency();
        if (concurrency < 1 || concurrency > properties.getGlobalMaxConcurrency()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    "concurrency 必须在 1 到 " + properties.getGlobalMaxConcurrency() + " 之间");
        }
        int maxAttempts = request.maxAttempts() == null ? properties.getDefaultMaxAttempts() : request.maxAttempts();
        if (maxAttempts < 1 || maxAttempts > 10) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "maxAttempts 必须在 1 到 10 之间");
        }

        Long providerId = null;
        Long httpTargetId = null;
        Long ragCorpusId = null;
        String targetDisplayName;
        String modelDisplay;
        long defaultTimeout = properties.getDefaultRequestTimeoutMs();
        TargetConfigSnapshot targetSnapshot;

        if (targetType == TargetType.HTTP) {
            if (request.httpTargetId() == null) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "HTTP 目标评测必须指定 httpTargetId");
            }
            HttpTargetEntity httpTarget = httpTargetService.getEntity(request.httpTargetId());
            httpTargetId = httpTarget.getId();
            targetDisplayName = httpTarget.getName();
            modelDisplay = httpTarget.getHttpMethod() + " " + summarizeUrl(httpTarget.getUrl());
            if (httpTarget.getDefaultTimeoutMs() != null) {
                defaultTimeout = httpTarget.getDefaultTimeoutMs();
            }
            targetSnapshot = TargetConfigSnapshot.forHttp(httpTarget);
        } else if (targetType == TargetType.RAG) {
            if (request.providerId() == null) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "RAG 目标评测必须指定生成模型 providerId");
            }
            if (request.ragCorpusId() == null) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "RAG 目标评测必须指定知识库 ragCorpusId");
            }
            ProviderConfigEntity provider = providerService.getEntity(request.providerId());
            RagCorpusEntity corpus = ragCorpusService.getEntity(request.ragCorpusId());
            RetrievalMode mode = isBlank(request.ragRetrievalMode())
                    ? RetrievalMode.HYBRID
                    : parseRetrievalMode(request.ragRetrievalMode());
            int topK = request.ragTopK() == null ? RagRetrievalService.DEFAULT_TOP_K : request.ragTopK();
            if (topK < 1 || topK > 20) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "ragTopK 必须在 1 到 20 之间");
            }
            double alpha = request.ragHybridAlpha() == null
                    ? RagRetrievalService.DEFAULT_HYBRID_ALPHA
                    : request.ragHybridAlpha();
            if (alpha < 0.0 || alpha > 1.0) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "ragHybridAlpha 必须在 0.0 到 1.0 之间");
            }
            Long embProviderId = request.ragEmbeddingProviderId() != null
                    ? request.ragEmbeddingProviderId()
                    : corpus.getEmbeddingProviderId();
            String embModel = !isBlank(request.ragEmbeddingModel())
                    ? request.ragEmbeddingModel().trim()
                    : corpus.getEmbeddingModel();

            providerId = provider.getId();
            ragCorpusId = corpus.getId();
            targetDisplayName = corpus.getName() + " · " + provider.getName();
            String genModel = isBlank(request.model()) ? provider.getDefaultModel() : request.model().trim();
            modelDisplay = mode.name() + "(K=" + topK + ") / " + genModel;
            targetSnapshot = TargetConfigSnapshot.forRag(
                    provider.getId(),
                    provider.getName(),
                    ProviderType.valueOf(provider.getProviderType()),
                    provider.getBaseUrl(),
                    genModel,
                    provider.getPricingJson(),
                    provider.getMockConfigJson(),
                    isBlank(request.systemPrompt()) ? RagTarget.DEFAULT_SYSTEM_PROMPT : request.systemPrompt().trim(),
                    isBlank(request.userPromptTemplate()) ? RagTarget.DEFAULT_USER_TEMPLATE : request.userPromptTemplate(),
                    corpus.getId(),
                    corpus.getName(),
                    mode.name(),
                    topK,
                    alpha,
                    embProviderId,
                    embModel);
        } else {
            if (request.providerId() == null) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "Prompt 目标评测必须指定 providerId");
            }
            ProviderConfigEntity provider = providerService.getEntity(request.providerId());
            providerId = provider.getId();
            targetDisplayName = provider.getName();
            modelDisplay = isBlank(request.model()) ? provider.getDefaultModel() : request.model().trim();
            targetSnapshot = new TargetConfigSnapshot(
                    targetType,
                    provider.getId(),
                    provider.getName(),
                    ProviderType.valueOf(provider.getProviderType()),
                    provider.getBaseUrl(),
                    modelDisplay,
                    provider.getPricingJson(),
                    provider.getMockConfigJson(),
                    isBlank(request.systemPrompt()) ? null : request.systemPrompt().trim(),
                    isBlank(request.userPromptTemplate()) ? "{{question}}" : request.userPromptTemplate());
        }

        long timeoutMs = request.requestTimeoutMs() == null ? defaultTimeout : request.requestTimeoutMs();
        if (timeoutMs < 1_000L || timeoutMs > 300_000L) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "requestTimeoutMs 必须在 1000 到 300000 之间");
        }
        double rateLimitPerSec = request.rateLimitPerSec() == null
                ? properties.getDefaultRateLimitPerSec()
                : request.rateLimitPerSec();
        if (rateLimitPerSec <= 0.0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "rateLimitPerSec 必须大于 0");
        }
        int rateLimitBurst = request.rateLimitBurst() == null
                ? properties.getDefaultRateLimitBurst()
                : request.rateLimitBurst();
        if (rateLimitBurst < 1) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "rateLimitBurst 必须大于等于 1");
        }
        if (request.maxCostUsd() != null && request.maxCostUsd().signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "maxCostUsd 必须大于 0");
        }
        if (request.maxTotalTokens() != null && request.maxTotalTokens() <= 0L) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "maxTotalTokens 必须大于 0");
        }

        String runName = isBlank(request.name())
                ? dataset.getName() + " v" + version.getVersionNo() + " · " + (targetType == TargetType.HTTP ? targetDisplayName : modelDisplay)
                : request.name().trim();

        if (request.gateRuleId() != null) {
            GateRuleEntity gateRule = gateRuleMapper.selectById(request.gateRuleId());
            if (gateRule == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "门禁规则不存在: " + request.gateRuleId());
            }
            if (!GateScope.RUN.name().equals(gateRule.getScope())) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "所选门禁规则作用域必须为 RUN");
            }
        }

        boolean ruleEvalEnabled = request.ruleEvalEnabled() == null || Boolean.TRUE.equals(request.ruleEvalEnabled());
        boolean llmJudgeEnabled = Boolean.TRUE.equals(request.llmJudgeEnabled());
        EvaluationConfigSnapshot evalSnapshot = buildEvaluationConfigSnapshot(
                ruleEvalEnabled,
                llmJudgeEnabled,
                request.judgeProviderId(),
                request.judgeModel(),
                request.judgePromptTemplate(),
                request.judgePassMinRawScore());
        String evaluatorConfigSnapshotJson = writeJson(evalSnapshot);
        String targetSnapshotJson = writeJson(targetSnapshot);
        final Long finalProviderId = providerId;
        final Long finalHttpTargetId = httpTargetId;
        final Long finalRagCorpusId = ragCorpusId;
        final String finalTargetDisplayName = targetDisplayName;
        final String finalModelDisplay = modelDisplay;

        // Commit run + pending results BEFORE dispatching virtual threads so workers always read committed rows
        EvalRunEntity created = transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            EvalRunEntity run = new EvalRunEntity();
            run.setName(runName);
            run.setRunType(EvalRunType.STANDARD.name());
            run.setStatus(EvalRunStatus.PENDING.name());
            run.setDatasetId(dataset.getId());
            run.setDatasetVersionId(version.getId());
            run.setDatasetNameSnapshot(dataset.getName());
            run.setDatasetVersionNo(version.getVersionNo());
            run.setTargetType(targetType.name());
            run.setProviderId(finalProviderId);
            run.setHttpTargetId(finalHttpTargetId);
            run.setRagCorpusId(finalRagCorpusId);
            run.setProviderNameSnapshot(finalTargetDisplayName);
            run.setModelSnapshot(finalModelDisplay);
            run.setTargetConfigSnapshotJson(targetSnapshotJson);
            run.setConcurrency(concurrency);
            run.setMaxAttempts(maxAttempts);
            run.setRequestTimeoutMs(timeoutMs);
            run.setRateLimitPerSec(rateLimitPerSec);
            run.setRateLimitBurst(rateLimitBurst);
            run.setMaxCostUsd(request.maxCostUsd());
            run.setMaxTotalTokens(request.maxTotalTokens());
            run.setRetryBaseDelayMs(properties.getDefaultRetryBaseDelayMs());
            run.setRetryMaxDelayMs(properties.getDefaultRetryMaxDelayMs());
            run.setTotalCases(cases.size());
            run.setCompletedCases(0);
            run.setSucceededCases(0);
            run.setFailedCases(0);
            run.setSkippedCases(0);
            run.setTotalInputTokens(0L);
            run.setTotalOutputTokens(0L);
            run.setTotalCostUsd(BigDecimal.ZERO);
            run.setBudgetExceeded(false);
            run.setInterruptedAttemptCount(0);
            run.setRateLimitDegraded(false);
            run.setCancelRequested(false);
            run.setTraceIncomplete(false);
            run.setTraceDroppedCount(0);
            run.setRuleEvalEnabled(ruleEvalEnabled);
            run.setLlmJudgeEnabled(llmJudgeEnabled);
            run.setGateRuleId(request.gateRuleId());
            run.setEvaluatorConfigSnapshotJson(evaluatorConfigSnapshotJson);
            run.setScoredCases(0);
            run.setPassedCases(0);
            run.setScoreFailedCases(0);
            run.setUnscoredCases(0);
            run.setCreatedAt(now);
            run.setUpdatedAt(now);
            runMapper.insert(run);

            for (DatasetCaseEntity c : cases) {
                CaseSnapshot cs = new CaseSnapshot(
                        c.getCaseKey(),
                        c.getCaseHash(),
                        c.getInputJson(),
                        c.getMessagesJson(),
                        c.getReferenceAnswer(),
                        c.getAssertionsJson(),
                        c.getExpectedDocIdsJson());
                EvalResultEntity result = new EvalResultEntity();
                result.setRunId(run.getId());
                result.setDatasetCaseId(c.getId());
                result.setCaseKey(c.getCaseKey());
                result.setCaseHash(c.getCaseHash());
                result.setCaseSnapshotJson(writeJson(cs));
                result.setTraceId(TraceIdGenerator.newTraceId());
                result.setStatus(EvalResultStatus.PENDING.name());
                result.setScoreConclusion(EvalScoreConclusion.UNSCORED.name());
                result.setAssertionTotal(0);
                result.setAssertionPassed(0);
                result.setAttemptCount(0);
                result.setHasInterruptedUnknown(false);
                result.setInputTokens(0);
                result.setOutputTokens(0);
                result.setEstimatedCostUsd(BigDecimal.ZERO);
                result.setVersion(0);
                result.setCreatedAt(now);
                result.setUpdatedAt(now);
                resultMapper.insert(result);
            }
            return run;
        });

        runExecutor.submitRun(created.getId());
        return EvalRunDetailView.fromEntity(created);
    }

    public EvalRunDetailView createRescoreAndStart(Long sourceRunId, RescoreRunRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "重评请求不能为空");
        }
        EvalRunEntity sourceRun = getRunOrThrow(sourceRunId);
        EvalRunStatus sourceStatus = EvalRunStatus.valueOf(sourceRun.getStatus());
        if (!sourceStatus.isTerminal()) {
            throw new BizException(
                    ErrorCode.INVALID_STATE,
                    "源评测任务尚未进入终态，无法发起 L2 离线重评: " + sourceStatus.name());
        }

        boolean ruleEvalEnabled = request.ruleEvalEnabled() == null || Boolean.TRUE.equals(request.ruleEvalEnabled());
        boolean llmJudgeEnabled = Boolean.TRUE.equals(request.llmJudgeEnabled());
        if (!ruleEvalEnabled && !llmJudgeEnabled) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "L2 离线重评至少需启用规则评分或 LLM-as-a-Judge 之一");
        }

        if (request.gateRuleId() != null) {
            GateRuleEntity gateRule = gateRuleMapper.selectById(request.gateRuleId());
            if (gateRule == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "门禁规则不存在: " + request.gateRuleId());
            }
            if (!GateScope.RUN.name().equals(gateRule.getScope())) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "所选门禁规则作用域必须为 RUN");
            }
        }

        int concurrency = request.concurrency() == null ? sourceRun.getConcurrency() : request.concurrency();
        if (concurrency < 1 || concurrency > properties.getGlobalMaxConcurrency()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    "concurrency 必须在 1 到 " + properties.getGlobalMaxConcurrency() + " 之间");
        }
        double rateLimitPerSec = request.rateLimitPerSec() == null
                ? sourceRun.getRateLimitPerSec()
                : request.rateLimitPerSec();
        if (rateLimitPerSec <= 0.0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "rateLimitPerSec 必须大于 0");
        }
        int rateLimitBurst = request.rateLimitBurst() == null
                ? sourceRun.getRateLimitBurst()
                : request.rateLimitBurst();
        if (rateLimitBurst < 1) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "rateLimitBurst 必须大于等于 1");
        }
        if (request.maxCostUsd() != null && request.maxCostUsd().signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "maxCostUsd 必须大于 0");
        }
        if (request.maxTotalTokens() != null && request.maxTotalTokens() <= 0L) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "maxTotalTokens 必须大于 0");
        }

        EvaluationConfigSnapshot evalSnapshot = buildEvaluationConfigSnapshot(
                ruleEvalEnabled,
                llmJudgeEnabled,
                request.judgeProviderId(),
                request.judgeModel(),
                request.judgePromptTemplate(),
                request.judgePassMinRawScore());
        String evaluatorConfigSnapshotJson = writeJson(evalSnapshot);

        List<EvalResultEntity> sourceResults = resultMapper.selectList(
                new LambdaQueryWrapper<EvalResultEntity>()
                        .eq(EvalResultEntity::getRunId, sourceRunId)
                        .orderByAsc(EvalResultEntity::getId));
        if (sourceResults.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "源评测任务不包含任何用例结果");
        }

        String rescoreName = isBlank(request.name())
                ? "[L2重评] " + sourceRun.getName()
                : request.name().trim();

        EvalRunEntity created = transactionTemplate.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            EvalRunEntity run = new EvalRunEntity();
            run.setName(rescoreName);
            run.setRunType(EvalRunType.RESCORE.name());
            run.setSourceRunId(sourceRun.getId());
            run.setStatus(EvalRunStatus.PENDING.name());
            run.setDatasetId(sourceRun.getDatasetId());
            run.setDatasetVersionId(sourceRun.getDatasetVersionId());
            run.setDatasetNameSnapshot(sourceRun.getDatasetNameSnapshot());
            run.setDatasetVersionNo(sourceRun.getDatasetVersionNo());
            run.setTargetType(sourceRun.getTargetType());
            run.setProviderId(sourceRun.getProviderId());
            run.setHttpTargetId(sourceRun.getHttpTargetId());
            run.setRagCorpusId(sourceRun.getRagCorpusId());
            run.setProviderNameSnapshot(sourceRun.getProviderNameSnapshot());
            run.setModelSnapshot(sourceRun.getModelSnapshot());
            run.setTargetConfigSnapshotJson(sourceRun.getTargetConfigSnapshotJson());
            run.setConcurrency(concurrency);
            run.setMaxAttempts(1);
            run.setRequestTimeoutMs(sourceRun.getRequestTimeoutMs());
            run.setRateLimitPerSec(rateLimitPerSec);
            run.setRateLimitBurst(rateLimitBurst);
            run.setMaxCostUsd(request.maxCostUsd());
            run.setMaxTotalTokens(request.maxTotalTokens());
            run.setRetryBaseDelayMs(sourceRun.getRetryBaseDelayMs());
            run.setRetryMaxDelayMs(sourceRun.getRetryMaxDelayMs());
            run.setTotalCases(sourceResults.size());
            run.setCompletedCases(0);
            run.setSucceededCases(0);
            run.setFailedCases(0);
            run.setSkippedCases(0);
            run.setTotalInputTokens(0L);
            run.setTotalOutputTokens(0L);
            run.setTotalCostUsd(BigDecimal.ZERO);
            run.setBudgetExceeded(false);
            run.setInterruptedAttemptCount(0);
            run.setRateLimitDegraded(false);
            run.setCancelRequested(false);
            run.setTraceIncomplete(false);
            run.setTraceDroppedCount(0);
            run.setRuleEvalEnabled(ruleEvalEnabled);
            run.setLlmJudgeEnabled(llmJudgeEnabled);
            run.setGateRuleId(request.gateRuleId());
            run.setEvaluatorConfigSnapshotJson(evaluatorConfigSnapshotJson);
            run.setScoredCases(0);
            run.setPassedCases(0);
            run.setScoreFailedCases(0);
            run.setUnscoredCases(0);
            run.setCreatedAt(now);
            run.setUpdatedAt(now);
            runMapper.insert(run);

            for (EvalResultEntity src : sourceResults) {
                EvalResultEntity copy = new EvalResultEntity();
                copy.setRunId(run.getId());
                copy.setDatasetCaseId(src.getDatasetCaseId());
                copy.setCaseKey(src.getCaseKey());
                copy.setCaseHash(src.getCaseHash());
                copy.setCaseSnapshotJson(src.getCaseSnapshotJson());
                copy.setTraceId(TraceIdGenerator.newTraceId());
                copy.setOutputText(src.getOutputText());
                copy.setLatencyMs(src.getLatencyMs());
                copy.setTtftMs(src.getTtftMs());
                copy.setInputTokens(0);
                copy.setOutputTokens(0);
                copy.setEstimatedCostUsd(BigDecimal.ZERO);
                copy.setScoreConclusion(EvalScoreConclusion.UNSCORED.name());
                copy.setAssertionTotal(0);
                copy.setAssertionPassed(0);
                copy.setAttemptCount(0);
                copy.setHasInterruptedUnknown(false);
                copy.setVersion(0);
                copy.setCreatedAt(now);
                copy.setUpdatedAt(now);

                if (EvalResultStatus.EXEC_SUCCEEDED.name().equals(src.getStatus())) {
                    copy.setStatus(EvalResultStatus.PENDING.name());
                } else {
                    // Carry over terminal non-succeeded rows as-is without calling target
                    copy.setStatus(src.getStatus());
                    copy.setErrorType(src.getErrorType());
                    copy.setErrorMessage(src.getErrorMessage());
                    copy.setFinishedAt(now);
                }
                resultMapper.insert(copy);
            }
            return run;
        });

        runExecutor.submitRun(created.getId());
        return EvalRunDetailView.fromEntity(created);
    }

    public List<EvalRunSummaryView> listRuns(EvalRunStatus statusFilter) {
        LambdaQueryWrapper<EvalRunEntity> query = new LambdaQueryWrapper<EvalRunEntity>()
                .orderByDesc(EvalRunEntity::getId);
        if (statusFilter != null) {
            query.eq(EvalRunEntity::getStatus, statusFilter.name());
        }
        return runMapper.selectList(query).stream()
                .map(EvalRunSummaryView::fromEntity)
                .toList();
    }

    public EvalRunDetailView getRunDetail(Long runId) {
        return EvalRunDetailView.fromEntity(getRunOrThrow(runId));
    }

    public List<EvalResultView> listResults(Long runId, EvalResultStatus statusFilter, String queryText) {
        return listResults(runId, statusFilter, null, queryText);
    }

    public List<EvalResultView> listResults(
            Long runId,
            EvalResultStatus statusFilter,
            EvalScoreConclusion scoreFilter,
            String queryText) {
        getRunOrThrow(runId);
        LambdaQueryWrapper<EvalResultEntity> wrapper = new LambdaQueryWrapper<EvalResultEntity>()
                .eq(EvalResultEntity::getRunId, runId)
                .orderByAsc(EvalResultEntity::getId);
        if (statusFilter != null) {
            wrapper.eq(EvalResultEntity::getStatus, statusFilter.name());
        }
        if (scoreFilter != null) {
            wrapper.eq(EvalResultEntity::getScoreConclusion, scoreFilter.name());
        }
        if (!isBlank(queryText)) {
            wrapper.like(EvalResultEntity::getCaseKey, queryText.trim());
        }
        return resultMapper.selectList(wrapper).stream()
                .map(EvalResultView::fromEntity)
                .toList();
    }

    public List<EvalScoreView> listScores(Long runId, Long resultId) {
        getRunOrThrow(runId);
        EvalResultEntity result = resultMapper.selectById(resultId);
        if (result == null || !runId.equals(result.getRunId())) {
            throw new BizException(ErrorCode.NOT_FOUND, "评测用例结果不存在: " + resultId);
        }
        return evalScoreMapper.findByResultIdOrdered(resultId).stream()
                .map(EvalScoreView::fromEntity)
                .toList();
    }

    public List<EvaluatorBreakdownView> getScoreBreakdown(Long runId) {
        getRunOrThrow(runId);
        return evalScoreMapper.aggregateByEvaluatorType(runId).stream()
                .map(EvaluatorBreakdownView::fromRow)
                .toList();
    }

    public RagRunMetricsView getRagMetrics(Long runId) {
        EvalRunEntity run = getRunOrThrow(runId);
        return ragMetricsAggregator.aggregate(run);
    }

    private RetrievalMode parseRetrievalMode(String raw) {
        try {
            return RetrievalMode.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "不支持的 RAG 检索模式: " + raw);
        }
    }

    public List<EvalAttemptView> listAttempts(Long runId, Long resultId) {
        getRunOrThrow(runId);
        EvalResultEntity result = resultMapper.selectById(resultId);
        if (result == null || !runId.equals(result.getRunId())) {
            throw new BizException(ErrorCode.NOT_FOUND, "评测用例结果不存在: " + resultId);
        }
        return attemptMapper.selectList(
                        new LambdaQueryWrapper<EvalAttemptEntity>()
                                .eq(EvalAttemptEntity::getEvalResultId, resultId)
                                .orderByAsc(EvalAttemptEntity::getAttemptNo))
                .stream()
                .map(EvalAttemptView::fromEntity)
                .toList();
    }

    public EvalRunDetailView cancelRun(Long runId) {
        EvalRunEntity run = getRunOrThrow(runId);
        EvalRunStatus current = EvalRunStatus.valueOf(run.getStatus());
        if (current.isTerminal()) {
            throw new BizException(ErrorCode.INVALID_STATE, "评测任务已处于终态，无法取消: " + current.name());
        }
        runMapper.markCancelRequested(runId, LocalDateTime.now());
        runExecutor.requestCancel(runId);
        return EvalRunDetailView.fromEntity(getRunOrThrow(runId));
    }

    public void deleteRun(Long runId) {
        transactionTemplate.executeWithoutResult(status -> {
            EvalRunEntity run = getRunOrThrow(runId);
            EvalRunStatus current = EvalRunStatus.valueOf(run.getStatus());
            if (!current.isTerminal()) {
                throw new BizException(
                        ErrorCode.INVALID_STATE,
                        "运行中的评测任务无法直接删除，请先取消并等待其进入终态: " + current.name());
            }
            gateResultMapper.deleteDiffResultsByRunId(runId);
            gateResultMapper.deleteByScopeAndTarget(GateScope.RUN.name(), runId);
            diffCaseMapper.deleteByRunId(runId);
            diffReportMapper.deleteByRunId(runId);
            traceSpanMapper.deleteByRunId(runId);
            evalScoreMapper.deleteByRunId(runId);
            usageRecordMapper.deleteByRunId(runId);
            attemptMapper.delete(new LambdaQueryWrapper<EvalAttemptEntity>()
                    .eq(EvalAttemptEntity::getRunId, runId));
            resultMapper.delete(new LambdaQueryWrapper<EvalResultEntity>()
                    .eq(EvalResultEntity::getRunId, runId));
            runMapper.deleteById(runId);
        });
    }

    private EvaluationConfigSnapshot buildEvaluationConfigSnapshot(
            boolean ruleEvalEnabled,
            boolean llmJudgeEnabled,
            Long judgeProviderId,
            String judgeModel,
            String judgePromptTemplate,
            Integer judgePassMinRawScore) {
        if (!llmJudgeEnabled) {
            return new EvaluationConfigSnapshot(ruleEvalEnabled);
        }
        if (judgeProviderId == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "启用 LLM-as-a-Judge 必须指定 judgeProviderId");
        }
        if (judgePassMinRawScore != null && (judgePassMinRawScore < 1 || judgePassMinRawScore > 5)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "judgePassMinRawScore 必须在 1 到 5 之间");
        }
        ProviderConfigEntity judgeProvider = providerService.getEntity(judgeProviderId);
        String resolvedJudgeModel = isBlank(judgeModel) ? judgeProvider.getDefaultModel() : judgeModel.trim();
        return EvaluationConfigSnapshot.withJudge(
                ruleEvalEnabled,
                judgeProvider.getId(),
                judgeProvider.getName(),
                ProviderType.valueOf(judgeProvider.getProviderType()),
                judgeProvider.getBaseUrl(),
                resolvedJudgeModel,
                judgeProvider.getPricingJson(),
                judgeProvider.getMockConfigJson(),
                isBlank(judgePromptTemplate) ? null : judgePromptTemplate.trim(),
                judgePassMinRawScore);
    }

    private EvalRunEntity getRunOrThrow(Long runId) {
        EvalRunEntity run = runMapper.selectById(runId);
        if (run == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "评测任务不存在: " + runId);
        }
        return run;
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize snapshot JSON", ex);
        }
    }

    private static String summarizeUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            String hostPort = uri.getPort() > 0 ? uri.getHost() + ":" + uri.getPort() : uri.getHost();
            String path = uri.getPath() == null ? "" : uri.getPath();
            String summary = hostPort + path;
            return summary.length() <= 100 ? summary : summary.substring(0, 100);
        } catch (Exception ex) {
            return rawUrl == null ? "" : (rawUrl.length() <= 100 ? rawUrl : rawUrl.substring(0, 100));
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
