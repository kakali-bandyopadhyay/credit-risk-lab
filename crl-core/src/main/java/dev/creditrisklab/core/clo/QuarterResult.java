package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.util.Map;

/** Complete quarter detail for the collateral, fee, notes, tests, and equity. */
public record QuarterResult(int quarter, CollateralPeriod pool, BigDecimal feeDue,
                            BigDecimal feePaid, Map<String, ClassFlows> classes,
                            Map<String, TestOutcome> tests, BigDecimal eqInterest,
                            BigDecimal eqPrincipal) {
    public QuarterResult {
        classes = Map.copyOf(classes);
        tests = Map.copyOf(tests);
    }
}
