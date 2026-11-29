package io.tracedelta.report;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EvaluatorDeltaView(
        String evaluatorType,
        long baseTotal,
        long basePassed,
        BigDecimal basePassRate,
        long candidateTotal,
        long candidatePassed,
        BigDecimal candidatePassRate,
        BigDecimal passRateDelta) {
}
