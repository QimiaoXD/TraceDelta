package io.tracedelta.evaluator;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class ContainsEvaluator implements RuleAssertionEvaluator {

    @Override
    public String type() {
        return "contains";
    }

    @Override
    public RuleEvalOutcome evaluate(RuleEvalContext context) {
        String output = context.outputText();
        List<String> targets = extractTargets(context.assertion().expected());
        if (targets.isEmpty()) {
            return RuleEvalOutcome.fail("Missing expected substring(s) for contains assertion", Map.of());
        }
        if (output == null) {
            return RuleEvalOutcome.fail("Output is null; expected substring(s): " + targets, Map.of("expected", targets));
        }

        JsonNode params = context.assertion().params();
        boolean caseSensitive = params == null || !params.has("caseSensitive") || params.get("caseSensitive").asBoolean(true);
        String mode = params != null && params.hasNonNull("mode")
                ? params.get("mode").asText().trim().toLowerCase(Locale.ROOT)
                : "all";

        String haystack = caseSensitive ? output : output.toLowerCase(Locale.ROOT);
        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String target : targets) {
            String needle = caseSensitive ? target : target.toLowerCase(Locale.ROOT);
            if (haystack.contains(needle)) {
                matched.add(target);
            } else {
                missing.add(target);
            }
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("mode", mode);
        detail.put("caseSensitive", caseSensitive);
        detail.put("matched", matched);
        detail.put("missing", missing);

        boolean passed = "any".equals(mode) ? !matched.isEmpty() : missing.isEmpty();
        if (passed) {
            return RuleEvalOutcome.pass("Matched expected substring(s): " + matched, detail);
        }
        return RuleEvalOutcome.fail("Missing expected substring(s): " + missing, detail);
    }

    static List<String> extractTargets(JsonNode expected) {
        if (expected == null || expected.isNull() || expected.isMissingNode()) {
            return List.of();
        }
        if (expected.isArray()) {
            List<String> list = new ArrayList<>(expected.size());
            for (JsonNode item : expected) {
                if (item != null && !item.isNull()) {
                    list.add(item.asText());
                }
            }
            return list;
        }
        return List.of(expected.asText());
    }
}
