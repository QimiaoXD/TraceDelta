package io.tracedelta.gate;

import java.time.LocalDateTime;
import java.util.List;

public record GateRuleView(
        Long id,
        String name,
        String description,
        String scope,
        boolean enabled,
        List<GateCondition> conditions,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
