package io.tracedelta.report;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

@TableName("eval_diff_case")
public class EvalDiffCaseEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long diffId;
    private String caseKey;
    private String alignmentStatus;
    private Boolean fairComparison;
    private Long baseResultId;
    private Long candidateResultId;
    private String baseTraceId;
    private String candidateTraceId;
    private String baseCaseHash;
    private String candidateCaseHash;
    private String baseStatus;
    private String candidateStatus;
    private String baseScoreConclusion;
    private String candidateScoreConclusion;
    private BigDecimal baseQualityScore;
    private BigDecimal candidateQualityScore;
    private BigDecimal qualityDelta;
    private Long baseLatencyMs;
    private Long candidateLatencyMs;
    private BigDecimal latencyRatio;
    private Integer baseTokens;
    private Integer candidateTokens;
    private BigDecimal tokenRatio;
    private BigDecimal baseCostUsd;
    private BigDecimal candidateCostUsd;
    private BigDecimal costRatio;
    private Boolean functionalRegressed;
    private Boolean functionalImproved;
    private Boolean qualityRegressed;
    private Boolean qualityImproved;
    private Boolean performanceRegressed;
    private Boolean costRegressed;
    private Boolean reliabilityRegressed;
    private Boolean reliabilityImproved;
    private Boolean anyRegressed;
    private String regressedDimensionsJson;
    private String diagnosticsJson;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getDiffId() { return diffId; }
    public void setDiffId(Long diffId) { this.diffId = diffId; }
    public String getCaseKey() { return caseKey; }
    public void setCaseKey(String caseKey) { this.caseKey = caseKey; }
    public String getAlignmentStatus() { return alignmentStatus; }
    public void setAlignmentStatus(String alignmentStatus) { this.alignmentStatus = alignmentStatus; }
    public Boolean getFairComparison() { return fairComparison; }
    public void setFairComparison(Boolean fairComparison) { this.fairComparison = fairComparison; }
    public Long getBaseResultId() { return baseResultId; }
    public void setBaseResultId(Long baseResultId) { this.baseResultId = baseResultId; }
    public Long getCandidateResultId() { return candidateResultId; }
    public void setCandidateResultId(Long candidateResultId) { this.candidateResultId = candidateResultId; }
    public String getBaseTraceId() { return baseTraceId; }
    public void setBaseTraceId(String baseTraceId) { this.baseTraceId = baseTraceId; }
    public String getCandidateTraceId() { return candidateTraceId; }
    public void setCandidateTraceId(String candidateTraceId) { this.candidateTraceId = candidateTraceId; }
    public String getBaseCaseHash() { return baseCaseHash; }
    public void setBaseCaseHash(String baseCaseHash) { this.baseCaseHash = baseCaseHash; }
    public String getCandidateCaseHash() { return candidateCaseHash; }
    public void setCandidateCaseHash(String candidateCaseHash) { this.candidateCaseHash = candidateCaseHash; }
    public String getBaseStatus() { return baseStatus; }
    public void setBaseStatus(String baseStatus) { this.baseStatus = baseStatus; }
    public String getCandidateStatus() { return candidateStatus; }
    public void setCandidateStatus(String candidateStatus) { this.candidateStatus = candidateStatus; }
    public String getBaseScoreConclusion() { return baseScoreConclusion; }
    public void setBaseScoreConclusion(String baseScoreConclusion) { this.baseScoreConclusion = baseScoreConclusion; }
    public String getCandidateScoreConclusion() { return candidateScoreConclusion; }
    public void setCandidateScoreConclusion(String candidateScoreConclusion) { this.candidateScoreConclusion = candidateScoreConclusion; }
    public BigDecimal getBaseQualityScore() { return baseQualityScore; }
    public void setBaseQualityScore(BigDecimal baseQualityScore) { this.baseQualityScore = baseQualityScore; }
    public BigDecimal getCandidateQualityScore() { return candidateQualityScore; }
    public void setCandidateQualityScore(BigDecimal candidateQualityScore) { this.candidateQualityScore = candidateQualityScore; }
    public BigDecimal getQualityDelta() { return qualityDelta; }
    public void setQualityDelta(BigDecimal qualityDelta) { this.qualityDelta = qualityDelta; }
    public Long getBaseLatencyMs() { return baseLatencyMs; }
    public void setBaseLatencyMs(Long baseLatencyMs) { this.baseLatencyMs = baseLatencyMs; }
    public Long getCandidateLatencyMs() { return candidateLatencyMs; }
    public void setCandidateLatencyMs(Long candidateLatencyMs) { this.candidateLatencyMs = candidateLatencyMs; }
    public BigDecimal getLatencyRatio() { return latencyRatio; }
    public void setLatencyRatio(BigDecimal latencyRatio) { this.latencyRatio = latencyRatio; }
    public Integer getBaseTokens() { return baseTokens; }
    public void setBaseTokens(Integer baseTokens) { this.baseTokens = baseTokens; }
    public Integer getCandidateTokens() { return candidateTokens; }
    public void setCandidateTokens(Integer candidateTokens) { this.candidateTokens = candidateTokens; }
    public BigDecimal getTokenRatio() { return tokenRatio; }
    public void setTokenRatio(BigDecimal tokenRatio) { this.tokenRatio = tokenRatio; }
    public BigDecimal getBaseCostUsd() { return baseCostUsd; }
    public void setBaseCostUsd(BigDecimal baseCostUsd) { this.baseCostUsd = baseCostUsd; }
    public BigDecimal getCandidateCostUsd() { return candidateCostUsd; }
    public void setCandidateCostUsd(BigDecimal candidateCostUsd) { this.candidateCostUsd = candidateCostUsd; }
    public BigDecimal getCostRatio() { return costRatio; }
    public void setCostRatio(BigDecimal costRatio) { this.costRatio = costRatio; }
    public Boolean getFunctionalRegressed() { return functionalRegressed; }
    public void setFunctionalRegressed(Boolean functionalRegressed) { this.functionalRegressed = functionalRegressed; }
    public Boolean getFunctionalImproved() { return functionalImproved; }
    public void setFunctionalImproved(Boolean functionalImproved) { this.functionalImproved = functionalImproved; }
    public Boolean getQualityRegressed() { return qualityRegressed; }
    public void setQualityRegressed(Boolean qualityRegressed) { this.qualityRegressed = qualityRegressed; }
    public Boolean getQualityImproved() { return qualityImproved; }
    public void setQualityImproved(Boolean qualityImproved) { this.qualityImproved = qualityImproved; }
    public Boolean getPerformanceRegressed() { return performanceRegressed; }
    public void setPerformanceRegressed(Boolean performanceRegressed) { this.performanceRegressed = performanceRegressed; }
    public Boolean getCostRegressed() { return costRegressed; }
    public void setCostRegressed(Boolean costRegressed) { this.costRegressed = costRegressed; }
    public Boolean getReliabilityRegressed() { return reliabilityRegressed; }
    public void setReliabilityRegressed(Boolean reliabilityRegressed) { this.reliabilityRegressed = reliabilityRegressed; }
    public Boolean getReliabilityImproved() { return reliabilityImproved; }
    public void setReliabilityImproved(Boolean reliabilityImproved) { this.reliabilityImproved = reliabilityImproved; }
    public Boolean getAnyRegressed() { return anyRegressed; }
    public void setAnyRegressed(Boolean anyRegressed) { this.anyRegressed = anyRegressed; }
    public String getRegressedDimensionsJson() { return regressedDimensionsJson; }
    public void setRegressedDimensionsJson(String regressedDimensionsJson) { this.regressedDimensionsJson = regressedDimensionsJson; }
    public String getDiagnosticsJson() { return diagnosticsJson; }
    public void setDiagnosticsJson(String diagnosticsJson) { this.diagnosticsJson = diagnosticsJson; }
}
