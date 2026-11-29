package io.tracedelta.evaluator;

import com.fasterxml.jackson.databind.JsonNode;
import io.tracedelta.target.http.JsonPathExtractor;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class JsonPathEqualsEvaluator implements RuleAssertionEvaluator {

    private final JsonPathExtractor jsonPathExtractor;

    public JsonPathEqualsEvaluator(JsonPathExtractor jsonPathExtractor) {
        this.jsonPathExtractor = jsonPathExtractor;
    }

    @Override
    public String type() {
        return "json_path_equals";
    }

    @Override
    public RuleEvalOutcome evaluate(RuleEvalContext context) {
        JsonNode params = context.assertion().params();
        String path = params != null && params.hasNonNull("path") ? params.get("path").asText().trim() : null;
        if (path == null || path.isEmpty()) {
            return RuleEvalOutcome.fail("Missing params.path for json_path_equals assertion", Map.of());
        }
        JsonNode expectedNode = context.assertion().expected();
        if (expectedNode == null || expectedNode.isNull() || expectedNode.isMissingNode()) {
            return RuleEvalOutcome.fail("Missing expected value for json_path_equals assertion", Map.of("path", path));
        }
        String expected = expectedNode.isValueNode() ? expectedNode.asText() : expectedNode.toString();

        Optional<String> extracted = jsonPathExtractor.extract(context.outputText(), path);
        if (extracted.isEmpty()) {
            return RuleEvalOutcome.fail(
                    "JSONPath not found or output is not valid JSON: " + path,
                    Map.of("path", path, "expected", expected));
        }

        boolean trim = params.has("trim") ? params.get("trim").asBoolean(true) : true;
        boolean caseSensitive = params.has("caseSensitive") ? params.get("caseSensitive").asBoolean(true) : true;

        String actual = extracted.get();
        String normActual = normalize(actual, trim, caseSensitive);
        String normExpected = normalize(expected, trim, caseSensitive);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("path", path);
        detail.put("expected", expected);
        detail.put("actual", actual);

        if (normActual.equals(normExpected)) {
            return RuleEvalOutcome.pass("JSONPath " + path + " matched expected value", detail);
        }
        return RuleEvalOutcome.fail(
                "JSONPath " + path + " mismatch: expected '" + expected + "', got '" + actual + "'",
                detail);
    }

    private static String normalize(String s, boolean trim, boolean caseSensitive) {
        String out = trim ? s.trim() : s;
        return caseSensitive ? out : out.toLowerCase(Locale.ROOT);
    }
}
