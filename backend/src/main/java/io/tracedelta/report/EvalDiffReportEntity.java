package io.tracedelta.report;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("eval_diff_report")
public class EvalDiffReportEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private Long baseRunId;
    private Long candidateRunId;
    private String baseRunNameSnapshot;
    private String candidateRunNameSnapshot;
    private String thresholdsJson;
    private Integer alignedCases;
    private Integer fairAlignedCases;
    private Integer unfairCases;
    private Integer baseOnlyCases;
    private Integer candidateOnlyCases;
    private Integer functionalRegressions;
    private Integer functionalImprovements;
    private Integer qualityRegressions;
    private Integer qualityImprovements;
    private Integer performanceRegressions;
    private Integer costRegressions;
    private Integer reliabilityRegressions;
    private Integer reliabilityImprovements;
    private BigDecimal basePassRate;
    private BigDecimal candidatePassRate;
    private BigDecimal passRateDelta;
    private BigDecimal baseAvgQualityScore;
    private BigDecimal candidateAvgQualityScore;
    private BigDecimal avgQualityScoreDelta;
    private Long baseAvgLatencyMs;
    private Long candidateAvgLatencyMs;
    private Long baseP95LatencyMs;
    private Long candidateP95LatencyMs;
    private Long baseTotalTokens;
    private Long candidateTotalTokens;
    private BigDecimal baseTotalCostUsd;
    private BigDecimal candidateTotalCostUsd;
    private BigDecimal baseExecFailureRate;
    private BigDecimal candidateExecFailureRate;
    private String summaryJson;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Long getBaseRunId() { return baseRunId; }
    public void setBaseRunId(Long baseRunId) { this.baseRunId = baseRunId; }
    public Long getCandidateRunId() { return candidateRunId; }
    public void setCandidateRunId(Long candidateRunId) { this.candidateRunId = candidateRunId; }
    public String getBaseRunNameSnapshot() { return baseRunNameSnapshot; }
    public void setBaseRunNameSnapshot(String baseRunNameSnapshot) { this.baseRunNameSnapshot = baseRunNameSnapshot; }
    public String getCandidateRunNameSnapshot() { return candidateRunNameSnapshot; }
    public void setCandidateRunNameSnapshot(String candidateRunNameSnapshot) { this.candidateRunNameSnapshot = candidateRunNameSnapshot; }
    public String getThresholdsJson() { return thresholdsJson; }
    public void setThresholdsJson(String thresholdsJson) { this.thresholdsJson = thresholdsJson; }
    public Integer getAlignedCases() { return alignedCases; }
    public void setAlignedCases(Integer alignedCases) { this.alignedCases = alignedCases; }
    public Integer getFairAlignedCases() { return fairAlignedCases; }
    public void setFairAlignedCases(Integer fairAlignedCases) { this.fairAlignedCases = fairAlignedCases; }
    public Integer getUnfairCases() { return unfairCases; }
    public void setUnfairCases(Integer unfairCases) { this.unfairCases = unfairCases; }
    public Integer getBaseOnlyCases() { return baseOnlyCases; }
    public void setBaseOnlyCases(Integer baseOnlyCases) { this.baseOnlyCases = baseOnlyCases; }
    public Integer getCandidateOnlyCases() { return candidateOnlyCases; }
    public void setCandidateOnlyCases(Integer candidateOnlyCases) { this.candidateOnlyCases = candidateOnlyCases; }
    public Integer getFunctionalRegressions() { return functionalRegressions; }
    public void setFunctionalRegressions(Integer functionalRegressions) { this.functionalRegressions = functionalRegressions; }
    public Integer getFunctionalImprovements() { return functionalImprovements; }
    public void setFunctionalImprovements(Integer functionalImprovements) { this.functionalImprovements = functionalImprovements; }
    public Integer getQualityRegressions() { return qualityRegressions; }
    public void setQualityRegressions(Integer qualityRegressions) { this.qualityRegressions = qualityRegressions; }
    public Integer getQualityImprovements() { return qualityImprovements; }
    public void setQualityImprovements(Integer qualityImprovements) { this.qualityImprovements = qualityImprovements; }
    public Integer getPerformanceRegressions() { return performanceRegressions; }
    public void setPerformanceRegressions(Integer performanceRegressions) { this.performanceRegressions = performanceRegressions; }
    public Integer getCostRegressions() { return costRegressions; }
    public void setCostRegressions(Integer costRegressions) { this.costRegressions = costRegressions; }
    public Integer getReliabilityRegressions() { return reliabilityRegressions; }
    public void setReliabilityRegressions(Integer reliabilityRegressions) { this.reliabilityRegressions = reliabilityRegressions; }
    public Integer getReliabilityImprovements() { return reliabilityImprovements; }
    public void setReliabilityImprovements(Integer reliabilityImprovements) { this.reliabilityImprovements = reliabilityImprovements; }
    public BigDecimal getBasePassRate() { return basePassRate; }
    public void setBasePassRate(BigDecimal basePassRate) { this.basePassRate = basePassRate; }
    public BigDecimal getCandidatePassRate() { return candidatePassRate; }
    public void setCandidatePassRate(BigDecimal candidatePassRate) { this.candidatePassRate = candidatePassRate; }
    public BigDecimal getPassRateDelta() { return passRateDelta; }
    public void setPassRateDelta(BigDecimal passRateDelta) { this.passRateDelta = passRateDelta; }
    public BigDecimal getBaseAvgQualityScore() { return baseAvgQualityScore; }
    public void setBaseAvgQualityScore(BigDecimal baseAvgQualityScore) { this.baseAvgQualityScore = baseAvgQualityScore; }
    public BigDecimal getCandidateAvgQualityScore() { return candidateAvgQualityScore; }
    public void setCandidateAvgQualityScore(BigDecimal candidateAvgQualityScore) { this.candidateAvgQualityScore = candidateAvgQualityScore; }
    public BigDecimal getAvgQualityScoreDelta() { return avgQualityScoreDelta; }
    public void setAvgQualityScoreDelta(BigDecimal avgQualityScoreDelta) { this.avgQualityScoreDelta = avgQualityScoreDelta; }
    public Long getBaseAvgLatencyMs() { return baseAvgLatencyMs; }
    public void setBaseAvgLatencyMs(Long baseAvgLatencyMs) { this.baseAvgLatencyMs = baseAvgLatencyMs; }
    public Long getCandidateAvgLatencyMs() { return candidateAvgLatencyMs; }
    public void setCandidateAvgLatencyMs(Long candidateAvgLatencyMs) { this.candidateAvgLatencyMs = candidateAvgLatencyMs; }
    public Long getBaseP95LatencyMs() { return baseP95LatencyMs; }
    public void setBaseP95LatencyMs(Long baseP95LatencyMs) { this.baseP95LatencyMs = baseP95LatencyMs; }
    public Long getCandidateP95LatencyMs() { return candidateP95LatencyMs; }
    public void setCandidateP95LatencyMs(Long candidateP95LatencyMs) { this.candidateP95LatencyMs = candidateP95LatencyMs; }
    public Long getBaseTotalTokens() { return baseTotalTokens; }
    public void setBaseTotalTokens(Long baseTotalTokens) { this.baseTotalTokens = baseTotalTokens; }
    public Long getCandidateTotalTokens() { return candidateTotalTokens; }
    public void setCandidateTotalTokens(Long candidateTotalTokens) { this.candidateTotalTokens = candidateTotalTokens; }
    public BigDecimal getBaseTotalCostUsd() { return baseTotalCostUsd; }
    public void setBaseTotalCostUsd(BigDecimal baseTotalCostUsd) { this.baseTotalCostUsd = baseTotalCostUsd; }
    public BigDecimal getCandidateTotalCostUsd() { return candidateTotalCostUsd; }
    public void setCandidateTotalCostUsd(BigDecimal candidateTotalCostUsd) { this.candidateTotalCostUsd = candidateTotalCostUsd; }
    public BigDecimal getBaseExecFailureRate() { return baseExecFailureRate; }
    public void setBaseExecFailureRate(BigDecimal baseExecFailureRate) { this.baseExecFailureRate = baseExecFailureRate; }
    public BigDecimal getCandidateExecFailureRate() { return candidateExecFailureRate; }
    public void setCandidateExecFailureRate(BigDecimal candidateExecFailureRate) { this.candidateExecFailureRate = candidateExecFailureRate; }
    public String getSummaryJson() { return summaryJson; }
    public void setSummaryJson(String summaryJson) { this.summaryJson = summaryJson; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
