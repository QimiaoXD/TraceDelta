package io.tracedelta.runner;

import java.util.Collection;

/**
 * Honest accounting provenance for USD cost on a call, case, or run.
 *
 * <ul>
 *   <li>{@link #REPORTED}: Upstream API reported token usage and explicit pricing was configured.</li>
 *   <li>{@link #ESTIMATED}: Token usage was locally estimated (or Mock with simulated pricing) with explicit pricing.</li>
 *   <li>{@link #KNOWN_ZERO}: Verified zero spend (e.g., rule-only RESCORE, Mock without simulated pricing, or zero paid calls).</li>
 *   <li>{@link #UNKNOWN}: Real external call occurred without valid pricing configuration (cost cannot be verified; cost gate fails closed).</li>
 * </ul>
 */
public enum CostAccountingStatus {
    REPORTED,
    ESTIMATED,
    KNOWN_ZERO,
    UNKNOWN;

    public static CostAccountingStatus combine(CostAccountingStatus a, CostAccountingStatus b) {
        if (a == null) {
            return b == null ? KNOWN_ZERO : b;
        }
        if (b == null) {
            return a;
        }
        if (a == UNKNOWN || b == UNKNOWN) {
            return UNKNOWN;
        }
        if (a == ESTIMATED || b == ESTIMATED) {
            return ESTIMATED;
        }
        if (a == REPORTED || b == REPORTED) {
            return REPORTED;
        }
        return KNOWN_ZERO;
    }

    public static CostAccountingStatus combineAll(Collection<CostAccountingStatus> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return KNOWN_ZERO;
        }
        CostAccountingStatus acc = KNOWN_ZERO;
        for (CostAccountingStatus s : statuses) {
            acc = combine(acc, s);
        }
        return acc;
    }

    public static CostAccountingStatus parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return CostAccountingStatus.valueOf(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
