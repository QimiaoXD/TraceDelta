package io.tracedelta.evaluator;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.stereotype.Component;

@Component
public class RegexEvaluator implements RuleAssertionEvaluator {

    private static final int DEFAULT_MAX_CHAR_ACCESS_STEPS = 200_000;

    private final int maxCharAccessSteps;

    public RegexEvaluator() {
        this(DEFAULT_MAX_CHAR_ACCESS_STEPS);
    }

    RegexEvaluator(int maxCharAccessSteps) {
        this.maxCharAccessSteps = maxCharAccessSteps;
    }

    @Override
    public String type() {
        return "regex";
    }

    @Override
    public RuleEvalOutcome evaluate(RuleEvalContext context) {
        JsonNode expectedNode = context.assertion().expected();
        if (expectedNode == null || expectedNode.isNull() || expectedNode.isMissingNode()) {
            return RuleEvalOutcome.fail("Missing expected regex pattern", Map.of());
        }
        String patternText = expectedNode.asText();
        if (patternText == null || patternText.isEmpty()) {
            return RuleEvalOutcome.fail("Expected regex pattern is empty", Map.of());
        }

        JsonNode params = context.assertion().params();
        boolean fullMatch = params != null && params.has("fullMatch") && params.get("fullMatch").asBoolean(false);
        boolean caseSensitive = params == null || !params.has("caseSensitive") || params.get("caseSensitive").asBoolean(true);

        int flags = caseSensitive ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        Pattern pattern;
        try {
            pattern = Pattern.compile(patternText, flags);
        } catch (PatternSyntaxException ex) {
            return RuleEvalOutcome.fail(
                    "Invalid regex pattern: " + ex.getDescription(),
                    Map.of("pattern", patternText));
        }

        String output = context.outputText();
        if (output == null) {
            return RuleEvalOutcome.fail("Output is null; regex did not match", Map.of("pattern", patternText));
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("pattern", patternText);
        detail.put("fullMatch", fullMatch);
        detail.put("caseSensitive", caseSensitive);

        try {
            Matcher matcher = pattern.matcher(new BoundedCharSequence(output, maxCharAccessSteps));
            boolean matched = fullMatch ? matcher.matches() : matcher.find();
            if (matched) {
                return RuleEvalOutcome.pass("Regex matched", detail);
            }
            return RuleEvalOutcome.fail("Output did not match regex: " + patternText, detail);
        } catch (RegexStepLimitExceeded ex) {
            detail.put("stepLimit", maxCharAccessSteps);
            return RuleEvalOutcome.fail(
                    "Regex step limit exceeded (possible catastrophic backtracking)",
                    detail);
        }
    }

    private static final class RegexStepLimitExceeded extends RuntimeException {}

    private static final class BoundedCharSequence implements CharSequence {
        private final CharSequence delegate;
        private final int maxSteps;
        private final int[] steps;

        BoundedCharSequence(CharSequence delegate, int maxSteps) {
            this(delegate, maxSteps, new int[] {0});
        }

        private BoundedCharSequence(CharSequence delegate, int maxSteps, int[] steps) {
            this.delegate = delegate;
            this.maxSteps = maxSteps;
            this.steps = steps;
        }

        @Override
        public int length() {
            return delegate.length();
        }

        @Override
        public char charAt(int index) {
            if (++steps[0] > maxSteps) {
                throw new RegexStepLimitExceeded();
            }
            return delegate.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new BoundedCharSequence(delegate.subSequence(start, end), maxSteps, steps);
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }
}
