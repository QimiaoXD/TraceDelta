package io.tracedelta.report;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;

@JsonIgnoreProperties(ignoreUnknown = true)
public record DiffThresholds(
        BigDecimal qualityDropThreshold,
        BigDecimal latencyRatioThreshold,
        Long latencyMinDeltaMs,
        BigDecimal tokenRatioThreshold,
        Integer tokenMinDelta,
        BigDecimal costRatioThreshold,
        BigDecimal costMinDeltaUsd) {

    public static DiffThresholds fromProperties(DiffProperties props) {
        return new DiffThresholds(
                props.getQualityDropThreshold(),
                props.getLatencyRatioThreshold(),
                props.getLatencyMinDeltaMs(),
                props.getTokenRatioThreshold(),
                props.getTokenMinDelta(),
                props.getCostRatioThreshold(),
                props.getCostMinDeltaUsd());
    }

    public static DiffThresholds merge(DiffThresholds overrides, DiffProperties defaults) {
        if (overrides == null) {
            return fromProperties(defaults);
        }
        return new DiffThresholds(
                overrides.qualityDropThreshold() != null ? overrides.qualityDropThreshold() : defaults.getQualityDropThreshold(),
                overrides.latencyRatioThreshold() != null ? overrides.latencyRatioThreshold() : defaults.getLatencyRatioThreshold(),
                overrides.latencyMinDeltaMs() != null ? overrides.latencyMinDeltaMs() : defaults.getLatencyMinDeltaMs(),
                overrides.tokenRatioThreshold() != null ? overrides.tokenRatioThreshold() : defaults.getTokenRatioThreshold(),
                overrides.tokenMinDelta() != null ? overrides.tokenMinDelta() : defaults.getTokenMinDelta(),
                overrides.costRatioThreshold() != null ? overrides.costRatioThreshold() : defaults.getCostRatioThreshold(),
                overrides.costMinDeltaUsd() != null ? overrides.costMinDeltaUsd() : defaults.getCostMinDeltaUsd());
    }
}
