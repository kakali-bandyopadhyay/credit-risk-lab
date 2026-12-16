package dev.creditrisklab.core.clo;

import java.math.BigDecimal;

/** Quarterly note balance and cash-flow detail. */
public record ClassFlows(BigDecimal bop, BigDecimal intDue, BigDecimal intPaid,
                         BigDecimal intShort, BigDecimal prinDiverted,
                         BigDecimal prinPaid, BigDecimal eop) { }
