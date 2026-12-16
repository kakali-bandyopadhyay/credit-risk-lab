package dev.creditrisklab.core.clo;

/** Scenario assumptions for collateral defaults, prepayments, and recoveries. */
public record Scenario(String name, DefaultModel defaults, double annualCpr, double recovery) {
    public Scenario {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        if (defaults == null) throw new IllegalArgumentException("defaults is required");
        Rates.quarterly(annualCpr);
        if (!Double.isFinite(recovery) || recovery < 0 || recovery > 1) {
            throw new IllegalArgumentException("recovery must be between 0 and 1");
        }
    }
}
