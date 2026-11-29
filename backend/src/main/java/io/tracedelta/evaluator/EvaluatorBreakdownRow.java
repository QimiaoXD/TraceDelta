package io.tracedelta.evaluator;

import java.math.BigDecimal;

public class EvaluatorBreakdownRow {

    private String evaluatorType;
    private Long totalCount;
    private Long passedCount;
    private BigDecimal avgScore;

    public String getEvaluatorType() { return evaluatorType; }
    public void setEvaluatorType(String evaluatorType) { this.evaluatorType = evaluatorType; }
    public Long getTotalCount() { return totalCount; }
    public void setTotalCount(Long totalCount) { this.totalCount = totalCount; }
    public Long getPassedCount() { return passedCount; }
    public void setPassedCount(Long passedCount) { this.passedCount = passedCount; }
    public BigDecimal getAvgScore() { return avgScore; }
    public void setAvgScore(BigDecimal avgScore) { this.avgScore = avgScore; }
}
