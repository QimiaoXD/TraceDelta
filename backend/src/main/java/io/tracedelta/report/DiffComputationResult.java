package io.tracedelta.report;

import java.util.List;

public record DiffComputationResult(
        EvalDiffReportEntity report,
        List<EvalDiffCaseEntity> cases,
        List<EvaluatorDeltaView> evaluatorDeltas) {
}
