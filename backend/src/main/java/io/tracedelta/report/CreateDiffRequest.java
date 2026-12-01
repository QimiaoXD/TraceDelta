package io.tracedelta.report;

import jakarta.validation.constraints.NotNull;

public record CreateDiffRequest(
        String name,
        @NotNull(message = "baseRunId 不能为空") Long baseRunId,
        @NotNull(message = "candidateRunId 不能为空") Long candidateRunId,
        DiffThresholds thresholds,
        Long gateRuleId) {

    public CreateDiffRequest(
            String name,
            Long baseRunId,
            Long candidateRunId,
            DiffThresholds thresholds) {
        this(name, baseRunId, candidateRunId, thresholds, null);
    }
}
