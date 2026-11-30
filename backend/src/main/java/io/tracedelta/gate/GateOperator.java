package io.tracedelta.gate;

public enum GateOperator {
    GTE(">="),
    LTE("<=");

    private final String symbol;

    GateOperator(String symbol) {
        this.symbol = symbol;
    }

    public String symbol() {
        return symbol;
    }
}
