package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Monetary arithmetic shared by the Excel oracle and the Java model. */
public final class Money {
    public static final BigDecimal QUARTER = new BigDecimal("0.25");
    public static final BigDecimal ZERO = new BigDecimal("0.00");

    private Money() { }

    public static BigDecimal round(BigDecimal value) {
        if (value == null) throw new IllegalArgumentException("money value is required");
        return value.setScale(2, RoundingMode.HALF_EVEN);
    }

    public static BigDecimal rate(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("rate must be finite");
        return BigDecimal.valueOf(value);
    }
}
