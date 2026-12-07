package dev.creditrisklab.core.cds;

import java.util.Locale;

/**
 * Signals that a par quote cannot be represented by a bucket hazard inside the model
 * domain {@code [0, 5]} - the bootstrap's only failure mode.
 *
 * <p>{@link Side#LOW} means even a zero hazard over-prices the tenor, so the quote needs
 * a negative forward hazard. {@link Side#HIGH} means a hazard of 5 still under-prices it.
 * The exception carries the residuals at both ends of the bracket,
 * {@code f(lambda) = s_model(lambda) - s_quote}, so a caller can report how far out of
 * range the quote is; the service maps it to HTTP 422 naming the tenor and side.</p>
 */
public final class HazardOutOfRangeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Which end of the feasible hazard range the quote fell outside. */
    public enum Side {
        /** The quote needs a hazard below zero: even {@code lambda = 0} is too high a spread. */
        LOW,
        /** The quote needs a hazard above 5: even {@code lambda = 5} is too low a spread. */
        HIGH
    }

    private final double tenor;
    private final Side side;
    private final double fAtZero;
    private final double fAtCap;

    /**
     * @param tenor  tenor of the failing bucket, in years
     * @param side   {@link Side#LOW} or {@link Side#HIGH}
     * @param fAtZero residual at {@code lambda = 0}
     * @param fAtCap  residual at {@code lambda = }{@value CdsBootstrapper#MAX_HAZARD}
     */
    public HazardOutOfRangeException(double tenor, Side side, double fAtZero, double fAtCap) {
        super(String.format(Locale.ROOT,
                "hazard out of range at %sY (%s): f(0) = %s, f(%s) = %s",
                tenor, side, fAtZero, CdsBootstrapper.MAX_HAZARD, fAtCap));
        this.tenor = tenor;
        this.side = side;
        this.fAtZero = fAtZero;
        this.fAtCap = fAtCap;
    }

    /** Tenor of the failing bucket, in years. */
    public double tenor() {
        return tenor;
    }

    /** Which bound was violated. */
    public Side side() {
        return side;
    }

    /** {@code s_model(0) - s_quote}, a decimal spread difference. */
    public double fAtZero() {
        return fAtZero;
    }

    /** {@code s_model(5) - s_quote}, a decimal spread difference. */
    public double fAtCap() {
        return fAtCap;
    }
}
