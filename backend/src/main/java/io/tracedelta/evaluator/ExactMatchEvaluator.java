package io.tracedelta.evaluator;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class ExactMatchEvaluator implements RuleAssertionEvaluator {

    @Override
    public String type() {
        return "exact_match";
    }

    @Override
    public RuleEvalOutcome evaluate(RuleEvalContext context) {
        JsonNode expectedNode = context.assertion().expected();
        String expected = (expectedNode != null && !expectedNode.isNull() && !expectedNode.isMissingNode())
                ? expectedNode.asText()
                : (context.caseSnapshot() == null ? null : context.caseSnapshot().referenceAnswer());
        if (expected == null) {
            return RuleEvalOutcome.fail("Missing expected text and referenceAnswer for exact_match", Map.of());
        }
        String output = context.outputText();
        if (output == null) {
            return RuleEvalOutcome.fail("Output is null; expected exact match", Map.of("expected", expected));
        }

        JsonNode params = context.assertion().params();
        boolean trim = params == null || !params.has("trim") || params.get("trim").asBoolean(true);
        boolean caseSensitive = params == null || !params.has("caseSensitive") || params.get("caseSensitive").asBoolean(true);
        boolean normalizeWhitespace = params != null && params.has("normalizeWhitespace")
                && params.get("normalizeWhitespace").asBoolean(false);

        String normExpected = normalize(expected, trim, caseSensitive, normalizeWhitespace);
        String normActual = normalize(output, trim, caseSensitive, normalizeWhitespace);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("trim", trim);
        detail.put("caseSensitive", caseSensitive);
        detail.put("normalizeWhitespace", normalizeWhitespace);
        detail.put("expected", expected);

        if (normActual.equals(normExpected)) {
            return RuleEvalOutcome.pass("Exact match succeeded", detail);
        }
        return RuleEvalOutcome.fail("Output does not match expected text", detail);
    }

    private static String normalize(String text, boolean trim, boolean caseSensitive, boolean normalizeWhitespace) {
        String s = text;
        if (trim) {
            s = s.trim();
        }
        if (normalizeWhitespace) {
            s = s.replaceAll("\\s+", " ");
        }
        if (!caseSensitive) {
            s = s.toLowerCase(Locale.ROOT);
        }
        return s;
    }
}
