package io.tracedelta.gate;

import java.time.LocalDateTime;
import java.util.List;

public record GateResultView(
        Long id,
        Long gateRuleId,
        String gateRuleNameSnapshot,
        String scope,
        Long targetId,
        String targetNameSnapshot,
        String status,
        int totalChecks,
        int passedChecks,
        int failedChecks,
        List<GateCondition> ruleSnapshot,
        List<GateCheckTrigger> triggers,
        LocalDateTime evaluatedAt) {
}
