package io.tracedelta.report;

import jakarta.validation.constraints.NotNull;

public record CreateDiffRequest(
        String name,
        @NotNull(message = "baseRunId 不能为空") Long baseRunId,
        @NotNull(message = "candidateRunId 不能为空") Long candidateRunId,
        DiffThresholds thresholds) {
}
