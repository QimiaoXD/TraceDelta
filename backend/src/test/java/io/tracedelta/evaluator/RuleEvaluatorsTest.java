package io.tracedelta.evaluator;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.dataset.CaseAssertion;
import io.tracedelta.target.CaseSnapshot;
import io.tracedelta.target.http.JsonPathExtractor;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RuleEvaluatorsTest {

    private ObjectMapper objectMapper;
    private RuleEvaluatorRegistry registry;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        JsonPathExtractor jsonPathExtractor = new JsonPathExtractor(objectMapper);
        registry = new RuleEvaluatorRegistry(List.of(
                new JsonValidEvaluator(objectMapper),
                new ContainsEvaluator(),
                new NotContainsEvaluator(),
                new ExactMatchEvaluator(),
                new RegexEvaluator(),
                new JsonPathEqualsEvaluator(jsonPathExtractor)));
    }

    @Test
    void registryResolvesAllSixBuiltInEvaluatorsCaseInsensitively() {
        assertThat(registry.supportedTypes())
                .containsExactlyInAnyOrder(
                        "json_valid", "contains", "not_contains", "exact_match", "regex", "json_path_equals");
        assertThat(registry.find("JSON_VALID")).isPresent();
        assertThat(registry.find("  contains ")).isPresent();
        assertThat(registry.find("tool_call")).isEmpty();
    }

    @Test
    void jsonValidAcceptsCleanJsonRejectsTruncatedTrailingAndWrongRootType() throws Exception {
        RuleAssertionEvaluator eval = registry.find("json_valid").orElseThrow();

        RuleEvalOutcome validObj = eval.evaluate(ctx("{\"answer\":\"ok\"}", "json_valid", null, null));
        assertThat(validObj.passed()).isTrue();
        assertThat(validObj.score()).isEqualByComparingTo("1.0000");

        RuleEvalOutcome truncated = eval.evaluate(ctx("{\"answer\": \"", "json_valid", null, null));
        assertThat(truncated.passed()).isFalse();
        assertThat(truncated.score()).isEqualByComparingTo("0.0000");

        RuleEvalOutcome trailing = eval.evaluate(ctx("{\"a\":1} trailing", "json_valid", null, null));
        assertThat(trailing.passed()).isFalse();

        RuleEvalOutcome wrongRoot = eval.evaluate(
                ctx("[1,2,3]", "json_valid", null, "{\"rootType\":\"object\"}"));
        assertThat(wrongRoot.passed()).isFalse();

        RuleEvalOutcome rightArrayRoot = eval.evaluate(
                ctx("[1,2,3]", "json_valid", null, "{\"rootType\":\"array\"}"));
        assertThat(rightArrayRoot.passed()).isTrue();
    }

    @Test
    void containsSupportsCaseSensitivityAndAllOrAnyModes() throws Exception {
        RuleAssertionEvaluator eval = registry.find("contains").orElseThrow();

        assertThat(eval.evaluate(ctx("Java 21 Virtual Threads", "contains", "\"Virtual\"", null)).passed())
                .isTrue();
        assertThat(eval.evaluate(ctx("Java 21 Virtual Threads", "contains", "\"virtual\"", null)).passed())
                .isFalse();
        assertThat(eval.evaluate(
                        ctx("Java 21 Virtual Threads", "contains", "\"virtual\"", "{\"caseSensitive\":false}"))
                .passed())
                .isTrue();

        assertThat(eval.evaluate(
                        ctx("alpha beta", "contains", "[\"alpha\",\"gamma\"]", "{\"mode\":\"all\"}"))
                .passed())
                .isFalse();
        assertThat(eval.evaluate(
                        ctx("alpha beta", "contains", "[\"alpha\",\"gamma\"]", "{\"mode\":\"any\"}"))
                .passed())
                .isTrue();
        assertThat(eval.evaluate(ctx(null, "contains", "\"alpha\"", null)).passed()).isFalse();
    }

    @Test
    void notContainsRejectsForbiddenSubstrings() throws Exception {
        RuleAssertionEvaluator eval = registry.find("not_contains").orElseThrow();

        assertThat(eval.evaluate(ctx("正常回复内容", "not_contains", "\"报错\"", null)).passed()).isTrue();
        assertThat(eval.evaluate(ctx("系统发生 ERROR", "not_contains", "\"error\"", "{\"caseSensitive\":false}"))
                .passed())
                .isFalse();
        assertThat(eval.evaluate(ctx("包含敏感词 secret", "not_contains", "[\"password\",\"secret\"]", null))
                .passed())
                .isFalse();
    }

    @Test
    void exactMatchFallsBackToReferenceAnswerAndSupportsNormalization() throws Exception {
        RuleAssertionEvaluator eval = registry.find("exact_match").orElseThrow();

        assertThat(eval.evaluate(ctx("  42  ", "exact_match", "\"42\"", null)).passed()).isTrue();
        assertThat(eval.evaluate(ctx("  42  ", "exact_match", "\"42\"", "{\"trim\":false}")).passed()).isFalse();
        assertThat(eval.evaluate(ctx("Hello   World", "exact_match", "\"hello world\"",
                        "{\"caseSensitive\":false,\"normalizeWhitespace\":true}"))
                .passed())
                .isTrue();

        // Fallback to caseSnapshot.referenceAnswer when expected is omitted
        CaseSnapshot withRef = new CaseSnapshot("k1", "h1", "{\"question\":\"q\"}", null, "北京", null, null);
        RuleEvalOutcome fallbackOutcome = eval.evaluate(
                new RuleEvalContext(withRef, "北京\n", new CaseAssertion("exact_match", null, null), 0));
        assertThat(fallbackOutcome.passed()).isTrue();
    }

    @Test
    void regexHandlesMatchFullMatchInvalidSyntaxAndReDoSGuard() throws Exception {
        RuleAssertionEvaluator eval = registry.find("regex").orElseThrow();

        assertThat(eval.evaluate(ctx("Order #12345 confirmed", "regex", "\"#\\\\d{5}\"", null)).passed()).isTrue();
        assertThat(eval.evaluate(ctx("Order #12345 confirmed", "regex", "\"#\\\\d{5}\"", "{\"fullMatch\":true}"))
                .passed())
                .isFalse();
        assertThat(eval.evaluate(ctx("#12345", "regex", "\"#\\\\d{5}\"", "{\"fullMatch\":true}")).passed()).isTrue();

        RuleEvalOutcome badRegex = eval.evaluate(ctx("abc", "regex", "\"[unclosed\"", null));
        assertThat(badRegex.passed()).isFalse();
        assertThat(badRegex.score()).isEqualByComparingTo("0.0000");
        assertThat(badRegex.reason()).containsIgnoringCase("regex");

        long startMs = System.currentTimeMillis();
        RuleEvalOutcome redos = eval.evaluate(
                ctx("a".repeat(30) + "!", "regex", "\"^(.*a){12}z$\"", "{\"fullMatch\":true}"));
        long elapsedMs = System.currentTimeMillis() - startMs;
        assertThat(redos.passed()).isFalse();
        assertThat(redos.reason()).containsIgnoringCase("step limit");
        assertThat(elapsedMs).isLessThan(2000L);

        RegexEvaluator tightGuard = new RegexEvaluator(50);
        RuleEvalOutcome tightLimit = tightGuard.evaluate(
                ctx("x".repeat(100), "regex", "\"y\"", null));
        assertThat(tightLimit.passed()).isFalse();
        assertThat(tightLimit.reason()).containsIgnoringCase("step limit");
    }

    @Test
    void jsonPathEqualsExtractsAndComparesSafely() throws Exception {
        RuleAssertionEvaluator eval = registry.find("json_path_equals").orElseThrow();

        RuleEvalOutcome ok = eval.evaluate(
                ctx("{\"data\":{\"status\":\"OK\"}}", "json_path_equals", "\"ok\"",
                        "{\"path\":\"$.data.status\",\"caseSensitive\":false}"));
        assertThat(ok.passed()).isTrue();

        RuleEvalOutcome badJson = eval.evaluate(
                ctx("not-json", "json_path_equals", "\"OK\"", "{\"path\":\"$.data.status\"}"));
        assertThat(badJson.passed()).isFalse();
        assertThat(badJson.score()).isEqualByComparingTo("0.0000");

        RuleEvalOutcome missingPath = eval.evaluate(
                ctx("{\"data\":{}}", "json_path_equals", "\"OK\"", "{\"path\":\"$.data.status\"}"));
        assertThat(missingPath.passed()).isFalse();
    }

    private RuleEvalContext ctx(String output, String type, String expectedJson, String paramsJson) throws Exception {
        CaseAssertion assertion = new CaseAssertion(
                type,
                expectedJson == null ? null : objectMapper.readTree(expectedJson),
                paramsJson == null ? null : objectMapper.readTree(paramsJson));
        CaseSnapshot snapshot = new CaseSnapshot("k1", "h1", "{\"question\":\"q\"}", null, null, null, null);
        return new RuleEvalContext(snapshot, output, assertion, 0);
    }
}
