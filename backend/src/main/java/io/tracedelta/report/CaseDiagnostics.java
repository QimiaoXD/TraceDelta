package io.tracedelta.report;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CaseDiagnostics(
        String primaryStep,
        List<DiagnosticClue> clues) {

    public static CaseDiagnostics empty() {
        return new CaseDiagnostics(null, List.of());
    }
}
