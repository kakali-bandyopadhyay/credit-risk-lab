package dev.creditrisklab.core.clo;

import java.math.BigDecimal;

/** Applied result for one coverage test, including any cure diversion. */
public record TestOutcome(TestResult result, BigDecimal cure, boolean divertAll,
                          BigDecimal diverted) { }
