package io.tracedelta.evaluator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

public record RuleEvalOutcome(
        BigDecimal score,
        boolean passed,
        String reason,
        Map<String, Object> detail) {

    public static final BigDecimal SCORE_PASS = BigDecimal.ONE.setScale(4, RoundingMode.HALF_UP);
    public static final BigDecimal SCORE_FAIL = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);

    public static RuleEvalOutcome pass(String reason, Map<String, Object> detail) {
        return new RuleEvalOutcome(SCORE_PASS, true, reason, detail == null ? Map.of() : detail);
    }

    public static RuleEvalOutcome fail(String reason, Map<String, Object> detail) {
        return new RuleEvalOutcome(SCORE_FAIL, false, reason, detail == null ? Map.of() : detail);
    }
}
