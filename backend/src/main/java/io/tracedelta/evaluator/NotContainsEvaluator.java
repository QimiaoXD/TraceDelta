package io.tracedelta.evaluator;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class NotContainsEvaluator implements RuleAssertionEvaluator {

    @Override
    public String type() {
        return "not_contains";
    }

    @Override
    public RuleEvalOutcome evaluate(RuleEvalContext context) {
        List<String> forbidden = ContainsEvaluator.extractTargets(context.assertion().expected());
        if (forbidden.isEmpty()) {
            return RuleEvalOutcome.fail("Missing expected forbidden substring(s) for not_contains assertion", Map.of());
        }
        String output = context.outputText();
        if (output == null) {
            return RuleEvalOutcome.pass("Output is null; no forbidden substring present", Map.of("forbidden", forbidden));
        }

        JsonNode params = context.assertion().params();
        boolean caseSensitive = params == null || !params.has("caseSensitive") || params.get("caseSensitive").asBoolean(true);
        String haystack = caseSensitive ? output : output.toLowerCase(Locale.ROOT);

        List<String> hits = new ArrayList<>();
        for (String term : forbidden) {
            String needle = caseSensitive ? term : term.toLowerCase(Locale.ROOT);
            if (haystack.contains(needle)) {
                hits.add(term);
            }
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("caseSensitive", caseSensitive);
        detail.put("hits", hits);

        if (hits.isEmpty()) {
            return RuleEvalOutcome.pass("No forbidden substring found", detail);
        }
        return RuleEvalOutcome.fail("Output contains forbidden substring(s): " + hits, detail);
    }
}
