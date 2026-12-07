package dev.creditrisklab.core.math;

import java.util.Locale;

/**
 * Signals that a root finder was handed an interval whose endpoints have the same sign,
 * so there is no guarantee that a root exists inside it.
 *
 * <p>This is a programming error rather than a market-data error: the bootstrap is
 * expected to establish the sign change (and therefore the feasible hazard range)
 * before calling a solver. The bootstrap's own failure signal is
 * {@code HazardOutOfRangeException} in the {@code cds} package.</p>
 */
public final class NoBracketException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final double lo;
    private final double hi;
    private final double fLo;
    private final double fHi;

    public NoBracketException(double lo, double hi, double fLo, double fHi) {
        super(String.format(Locale.ROOT,
                "f(lo) and f(hi) have the same sign: f(%s) = %s, f(%s) = %s",
                lo, fLo, hi, fHi));
        this.lo = lo;
        this.hi = hi;
        this.fLo = fLo;
        this.fHi = fHi;
    }

    public double lo() {
        return lo;
    }

    public double hi() {
        return hi;
    }

    public double fLo() {
        return fLo;
    }

    public double fHi() {
        return fHi;
    }
}
