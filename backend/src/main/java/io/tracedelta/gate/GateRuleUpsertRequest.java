package io.tracedelta.gate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record GateRuleUpsertRequest(
        @NotBlank(message = "门禁规则名称不能为空") String name,
        String description,
        @NotNull(message = "scope 不能为空") GateScope scope,
        Boolean enabled,
        @NotEmpty(message = "门禁条件列表不能为空") List<GateCondition> conditions) {
}
