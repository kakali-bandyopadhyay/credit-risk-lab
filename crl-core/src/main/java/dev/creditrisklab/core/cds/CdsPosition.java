package dev.creditrisklab.core.cds;

/**
 * A single-name CDS position: side, notional, contract coupon and tenor.
 *
 * <p>Conventions (Spec section 5, K1): the coupon is a decimal spread (100 bp = 0.01),
 * the notional is a positive amount in currency units, and the side carries the sign
 * ({@link CdsSide}). The position is worth {@code V = side * N * (s_par(T) - c) * RPV01(T)}.</p>
 *
 * @param side          protection buyer or seller
 * @param notional      notional in currency units, strictly positive
 * @param couponDecimal contract coupon as a decimal, zero or positive
 * @param tenorYears    maturity in years, a whole number of quarters
 */
public record CdsPosition(CdsSide side, double notional, double couponDecimal, double tenorYears) {

    public CdsPosition {
        if (side == null) {
            throw new IllegalArgumentException("side is required");
        }
        if (!Double.isFinite(notional) || notional <= 0.0) {
            throw new IllegalArgumentException("notional must be finite and positive: " + notional);
        }
        if (!Double.isFinite(couponDecimal) || couponDecimal < 0.0) {
            throw new IllegalArgumentException(
                    "couponDecimal must be finite and non-negative: " + couponDecimal);
        }
        if (!Double.isFinite(tenorYears) || tenorYears <= 0.0) {
            throw new IllegalArgumentException(
                    "tenorYears must be finite and positive: " + tenorYears);
        }
    }

    /** {@code +1} for a buyer, {@code -1} for a seller. */
    public int direction() {
        return side.sign();
    }
}
