package io.tracedelta.gate;

import jakarta.validation.constraints.NotNull;

public record EvaluateGateRequest(
        @NotNull(message = "ruleId 不能为空") Long ruleId,
        @NotNull(message = "scope 不能为空") GateScope scope,
        @NotNull(message = "targetId 不能为空") Long targetId) {
}
