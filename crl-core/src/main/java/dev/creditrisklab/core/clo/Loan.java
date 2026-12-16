package dev.creditrisklab.core.clo;

import java.math.BigDecimal;

/** A performing loan position in the collateral pool. */
public record Loan(String id, BigDecimal par, String rating, double spread,
                   int maturityQuarter) {
    public Loan {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id is required");
        if (par == null || par.signum() < 0) throw new IllegalArgumentException("par must be non-negative");
        if (rating == null || rating.isBlank()) throw new IllegalArgumentException("rating is required");
        if (!Double.isFinite(spread) || spread < 0) throw new IllegalArgumentException("spread must be non-negative");
        if (maturityQuarter < 1) throw new IllegalArgumentException("maturityQuarter must be at least 1");
        par = Money.round(par);
    }

    public boolean isCcc() {
        String normalized = rating.trim().toUpperCase();
        return normalized.startsWith("CCC") || normalized.equals("CC")
                || normalized.equals("C") || normalized.equals("D");
    }
}
