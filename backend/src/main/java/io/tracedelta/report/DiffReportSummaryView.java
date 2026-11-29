package io.tracedelta.report;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record DiffReportSummaryView(
        Long id,
        String name,
        Long baseRunId,
        Long candidateRunId,
        String baseRunNameSnapshot,
        String candidateRunNameSnapshot,
        Integer alignedCases,
        Integer fairAlignedCases,
        Integer unfairCases,
        Integer baseOnlyCases,
        Integer candidateOnlyCases,
        Integer functionalRegressions,
        Integer functionalImprovements,
        Integer qualityRegressions,
        Integer qualityImprovements,
        Integer performanceRegressions,
        Integer costRegressions,
        Integer reliabilityRegressions,
        Integer reliabilityImprovements,
        BigDecimal basePassRate,
        BigDecimal candidatePassRate,
        BigDecimal passRateDelta,
        BigDecimal baseAvgQualityScore,
        BigDecimal candidateAvgQualityScore,
        BigDecimal avgQualityScoreDelta,
        LocalDateTime createdAt) {

    public static DiffReportSummaryView fromEntity(EvalDiffReportEntity e) {
        return new DiffReportSummaryView(
                e.getId(),
                e.getName(),
                e.getBaseRunId(),
                e.getCandidateRunId(),
                e.getBaseRunNameSnapshot(),
                e.getCandidateRunNameSnapshot(),
                e.getAlignedCases(),
                e.getFairAlignedCases(),
                e.getUnfairCases(),
                e.getBaseOnlyCases(),
                e.getCandidateOnlyCases(),
                e.getFunctionalRegressions(),
                e.getFunctionalImprovements(),
                e.getQualityRegressions(),
                e.getQualityImprovements(),
                e.getPerformanceRegressions(),
                e.getCostRegressions(),
                e.getReliabilityRegressions(),
                e.getReliabilityImprovements(),
                e.getBasePassRate(),
                e.getCandidatePassRate(),
                e.getPassRateDelta(),
                e.getBaseAvgQualityScore(),
                e.getCandidateAvgQualityScore(),
                e.getAvgQualityScoreDelta(),
                e.getCreatedAt());
    }
}
