package dev.creditrisklab.core.clo;

import java.math.BigDecimal;

/** Strategy for calculating loan defaults in a quarter. */
public interface DefaultModel {
    BigDecimal defaults(Loan loan, BigDecimal parBop, int quarter);
}
