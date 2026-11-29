package io.tracedelta.evaluator;

public interface RuleAssertionEvaluator {

    String type();

    RuleEvalOutcome evaluate(RuleEvalContext context);
}
