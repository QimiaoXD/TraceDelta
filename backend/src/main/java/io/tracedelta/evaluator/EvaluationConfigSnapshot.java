package io.tracedelta.evaluator;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EvaluationConfigSnapshot(boolean ruleEvalEnabled) {
}
