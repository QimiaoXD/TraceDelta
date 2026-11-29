package io.tracedelta.evaluator;

import io.tracedelta.dataset.CaseAssertion;
import io.tracedelta.target.CaseSnapshot;

public record RuleEvalContext(
        CaseSnapshot caseSnapshot,
        String outputText,
        CaseAssertion assertion,
        int assertionIndex) {
}
