package io.tracedelta.evaluator.judge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.tracedelta.evaluator.EvaluationConfigSnapshot;
import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class LlmJudgeResponseParser {

    private static final Pattern FENCED_JSON =
            Pattern.compile("```(?:json)?\\s*(\\{.*?\\})\\s*```", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private final ObjectMapper objectMapper;

    public LlmJudgeResponseParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public record ParsedJudgeVerdict(
            boolean valid,
            Integer rawScore,
            BigDecimal normalizedScore,
            boolean passed,
            String reason) {

        public static ParsedJudgeVerdict invalid(String reason) {
            return new ParsedJudgeVerdict(false, null, BigDecimal.ZERO.setScale(4), false, reason);
        }
    }

    public ParsedJudgeVerdict parse(String rawContent, int minRawScore) {
        if (rawContent == null || rawContent.isBlank()) {
            return ParsedJudgeVerdict.invalid("LLM Judge 输出解析失败：返回内容为空");
        }
        String candidateJson = extractJsonObject(rawContent.trim());
        if (candidateJson == null) {
            return ParsedJudgeVerdict.invalid("LLM Judge 输出解析失败：未找到合法 JSON 对象");
        }

        try {
            JsonNode root = objectMapper.readTree(candidateJson);
            if (!root.isObject() || !root.hasNonNull("score")) {
                return ParsedJudgeVerdict.invalid("LLM Judge 输出解析失败：缺少 score 字段");
            }
            JsonNode scoreNode = root.get("score");
            if (!scoreNode.isIntegralNumber()) {
                return ParsedJudgeVerdict.invalid("LLM Judge 输出解析失败：score 必须为 1-5 整数");
            }
            int rawScore = scoreNode.asInt();
            if (rawScore < 1 || rawScore > 5) {
                return ParsedJudgeVerdict.invalid("LLM Judge 输出解析失败：score 超出 1-5 范围 (" + rawScore + ")");
            }
            int threshold = EvaluationConfigSnapshot.clampMinRawScore(minRawScore);
            BigDecimal normalized = EvaluationConfigSnapshot.normalizeRawScore(rawScore);
            boolean passed = rawScore >= threshold;
            String reason = root.hasNonNull("reason") ? root.get("reason").asText().trim() : "";
            if (reason.isEmpty()) {
                reason = "LLM Judge 评分 " + rawScore + "/5（阈值 ≥ " + threshold + "/5）";
            }
            return new ParsedJudgeVerdict(true, rawScore, normalized, passed, reason);
        } catch (Exception ex) {
            return ParsedJudgeVerdict.invalid("LLM Judge 输出解析失败：" + ex.getMessage());
        }
    }

    private String extractJsonObject(String text) {
        if (text.startsWith("{") && text.endsWith("}")) {
            return text;
        }
        Matcher fenced = FENCED_JSON.matcher(text);
        if (fenced.find()) {
            return fenced.group(1).trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1).trim();
        }
        return null;
    }
}
