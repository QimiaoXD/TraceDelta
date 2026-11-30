package io.tracedelta.gate;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

@JsonIgnoreProperties(ignoreUnknown = true)
public record GateCondition(
        GateMetric metric,
        GateOperator operator,
        BigDecimal threshold,
        String description) {

    public GateCondition(GateMetric metric, GateOperator operator, BigDecimal threshold) {
        this(metric, operator, threshold, null);
    }
}
