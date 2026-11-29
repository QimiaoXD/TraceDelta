package io.tracedelta.target;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CaseSnapshot(
        String caseKey,
        String caseHash,
        String inputJson,
        String messagesJson,
        String referenceAnswer,
        String assertionsJson,
        String expectedDocIdsJson) {

    public CaseSnapshot(
            String caseKey,
            String caseHash,
            String inputJson,
            String messagesJson,
            String referenceAnswer) {
        this(caseKey, caseHash, inputJson, messagesJson, referenceAnswer, null, null);
    }
}
