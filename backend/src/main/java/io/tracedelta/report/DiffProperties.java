package io.tracedelta.report;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "tracedelta.diff")
public class DiffProperties {

    private BigDecimal qualityDropThreshold = new BigDecimal("0.20");
    private BigDecimal latencyRatioThreshold = new BigDecimal("1.50");
    private long latencyMinDeltaMs = 100L;
    private BigDecimal tokenRatioThreshold = new BigDecimal("1.30");
    private int tokenMinDelta = 20;
    private BigDecimal costRatioThreshold = new BigDecimal("1.30");
    private BigDecimal costMinDeltaUsd = new BigDecimal("0.0001");

    public BigDecimal getQualityDropThreshold() { return qualityDropThreshold; }
    public void setQualityDropThreshold(BigDecimal qualityDropThreshold) { this.qualityDropThreshold = qualityDropThreshold; }
    public BigDecimal getLatencyRatioThreshold() { return latencyRatioThreshold; }
    public void setLatencyRatioThreshold(BigDecimal latencyRatioThreshold) { this.latencyRatioThreshold = latencyRatioThreshold; }
    public long getLatencyMinDeltaMs() { return latencyMinDeltaMs; }
    public void setLatencyMinDeltaMs(long latencyMinDeltaMs) { this.latencyMinDeltaMs = latencyMinDeltaMs; }
    public BigDecimal getTokenRatioThreshold() { return tokenRatioThreshold; }
    public void setTokenRatioThreshold(BigDecimal tokenRatioThreshold) { this.tokenRatioThreshold = tokenRatioThreshold; }
    public int getTokenMinDelta() { return tokenMinDelta; }
    public void setTokenMinDelta(int tokenMinDelta) { this.tokenMinDelta = tokenMinDelta; }
    public BigDecimal getCostRatioThreshold() { return costRatioThreshold; }
    public void setCostRatioThreshold(BigDecimal costRatioThreshold) { this.costRatioThreshold = costRatioThreshold; }
    public BigDecimal getCostMinDeltaUsd() { return costMinDeltaUsd; }
    public void setCostMinDeltaUsd(BigDecimal costMinDeltaUsd) { this.costMinDeltaUsd = costMinDeltaUsd; }
}
