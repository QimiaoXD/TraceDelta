package io.tracedelta.evaluator;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class JsonValidEvaluator implements RuleAssertionEvaluator {

    private final ObjectReader strictReader;

    public JsonValidEvaluator(ObjectMapper objectMapper) {
        this.strictReader = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override
    public String type() {
        return "json_valid";
    }

    @Override
    public RuleEvalOutcome evaluate(RuleEvalContext context) {
        String output = context.outputText();
        if (output == null || output.isBlank()) {
            return RuleEvalOutcome.fail("Output is empty; expected valid JSON", Map.of("rootType", "none"));
        }
        JsonNode parsed;
        try {
            parsed = strictReader.readTree(output);
        } catch (Exception ex) {
            String msg = ex.getMessage() == null ? "parse error" : ex.getMessage();
            return RuleEvalOutcome.fail("Invalid JSON output: " + msg, Map.of("error", msg));
        }
        if (parsed == null || parsed.isMissingNode()) {
            return RuleEvalOutcome.fail("Invalid JSON output: empty document", Map.of());
        }

        String actualRoot = parsed.isObject() ? "object" : (parsed.isArray() ? "array" : parsed.getNodeType().name().toLowerCase(Locale.ROOT));
        JsonNode params = context.assertion().params();
        String expectedRoot = params != null && params.hasNonNull("rootType")
                ? params.get("rootType").asText().trim().toLowerCase(Locale.ROOT)
                : null;

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("actualRootType", actualRoot);
        if (expectedRoot != null && !expectedRoot.isBlank()) {
            detail.put("expectedRootType", expectedRoot);
            boolean matchesRoot = ("object".equals(expectedRoot) && parsed.isObject())
                    || ("array".equals(expectedRoot) && parsed.isArray());
            if (!matchesRoot) {
                return RuleEvalOutcome.fail(
                        "JSON root type mismatch: expected " + expectedRoot + ", got " + actualRoot,
                        detail);
            }
        }
        return RuleEvalOutcome.pass("Valid JSON (" + actualRoot + ")", detail);
    }
}
