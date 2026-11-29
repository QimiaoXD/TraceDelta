package io.tracedelta.report;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record DiagnosticClue(
        String code,
        String severity,
        String dimension,
        String spanKind,
        String summary,
        Map<String, Object> evidence) {
}
