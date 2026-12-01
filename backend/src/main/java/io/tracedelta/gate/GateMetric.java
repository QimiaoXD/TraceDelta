package io.tracedelta.gate;

public enum GateMetric {
    // RUN-scoped metrics
    PASS_RATE(GateScope.RUN, GateOperator.GTE, "评分通过率"),
    AVG_QUALITY_SCORE(GateScope.RUN, GateOperator.GTE, "平均质量分"),
    P95_LATENCY_MS(GateScope.RUN, GateOperator.LTE, "P95 延迟 (ms)"),
    EXEC_FAILURE_RATE(GateScope.RUN, GateOperator.LTE, "执行失败率"),
    TOTAL_COST_USD(GateScope.RUN, GateOperator.LTE, "总费用 (USD)"),

    // DIFF-scoped metrics
    FUNCTIONAL_REGRESSIONS(GateScope.DIFF, GateOperator.LTE, "功能退化用例数"),
    QUALITY_REGRESSIONS(GateScope.DIFF, GateOperator.LTE, "质量退化用例数"),
    PERFORMANCE_REGRESSIONS(GateScope.DIFF, GateOperator.LTE, "性能退化用例数"),
    COST_REGRESSIONS(GateScope.DIFF, GateOperator.LTE, "成本退化用例数"),
    RELIABILITY_REGRESSIONS(GateScope.DIFF, GateOperator.LTE, "可靠性退化用例数"),
    PASS_RATE_DELTA(GateScope.DIFF, GateOperator.GTE, "通过率变化量"),
    AVG_QUALITY_DELTA(GateScope.DIFF, GateOperator.GTE, "平均质量分变化量"),
    UNFAIR_CASES(GateScope.DIFF, GateOperator.LTE, "非公平对比用例数"),
    ALIGNED_CASES(GateScope.DIFF, GateOperator.GTE, "共同用例数"),
    FAIR_ALIGNED_CASES(GateScope.DIFF, GateOperator.GTE, "可比样本数（同 Key 同 Hash）"),
    PAIRED_COVERAGE_RATIO(GateScope.DIFF, GateOperator.GTE, "配对覆盖率"),
    SCORING_CONFIG_COMPATIBLE(GateScope.DIFF, GateOperator.GTE, "评分配置兼容性");

    private final GateScope scope;
    private final GateOperator defaultOperator;
    private final String displayName;

    GateMetric(GateScope scope, GateOperator defaultOperator, String displayName) {
        this.scope = scope;
        this.defaultOperator = defaultOperator;
        this.displayName = displayName;
    }

    public GateScope scope() {
        return scope;
    }

    public GateOperator defaultOperator() {
        return defaultOperator;
    }

    public String displayName() {
        return displayName;
    }
}
