package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.util.Map;

/** Quarter-level collateral collections, balances, and OC numerator. */
public record CollateralPeriod(int quarter, BigDecimal parBop, BigDecimal defaults,
                               BigDecimal interest, BigDecimal scheduled,
                               BigDecimal prepay, BigDecimal recoveries,
                               BigDecimal principalProceeds, BigDecimal parEop,
                               BigDecimal cccParEop, BigDecimal cccHaircut,
                               BigDecimal ocNumerator,
                               Map<String, BigDecimal> loanParEop) {
    public CollateralPeriod {
        loanParEop = Map.copyOf(loanParEop);
    }
}
