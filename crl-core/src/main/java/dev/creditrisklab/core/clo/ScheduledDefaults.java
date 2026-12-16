package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.util.Map;

/** Full-loan defaults on the configured quarter. */
public record ScheduledDefaults(Map<String, Integer> defaultQuarterByLoan) implements DefaultModel {
    public ScheduledDefaults {
        if (defaultQuarterByLoan == null) throw new IllegalArgumentException("defaultQuarterByLoan is required");
        defaultQuarterByLoan = Map.copyOf(defaultQuarterByLoan);
    }

    @Override
    public BigDecimal defaults(Loan loan, BigDecimal parBop, int quarter) {
        return defaultQuarterByLoan.getOrDefault(loan.id(), -1) == quarter ? Money.round(parBop) : Money.ZERO;
    }
}
