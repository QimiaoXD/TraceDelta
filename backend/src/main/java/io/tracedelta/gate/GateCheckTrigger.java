package io.tracedelta.gate;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

@JsonIgnoreProperties(ignoreUnknown = true)
public record GateCheckTrigger(
        GateMetric metric,
        GateOperator operator,
        BigDecimal threshold,
        BigDecimal actualValue,
        boolean passed,
        String message) {
}
