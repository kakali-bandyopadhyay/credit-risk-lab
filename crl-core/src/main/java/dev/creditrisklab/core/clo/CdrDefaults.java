package dev.creditrisklab.core.clo;

import java.math.BigDecimal;

/** Pro-rata defaults at the effective quarterly CDR. */
public record CdrDefaults(double annualCdr) implements DefaultModel {
    public CdrDefaults {
        Rates.quarterly(annualCdr);
    }

    @Override
    public BigDecimal defaults(Loan loan, BigDecimal parBop, int quarter) {
        return Money.round(parBop.multiply(Money.rate(Rates.quarterly(annualCdr))));
    }
}
