package dev.creditrisklab.core.math;

import java.util.Locale;

/**
 * Signals that a root finder exhausted its iteration budget before the bracket closed
 * to the requested tolerance.
 *
 * <p>This is a numeric failure, not a market-data failure: the interval did bracket a
 * root, but the solver was not given enough iterations (or the function is pathological).
 * The service maps it to HTTP 422 non-convergence, alongside - but distinct from - the
 * {@code HazardOutOfRangeException} raised when a quote is infeasible.</p>
 */
public final class NonConvergenceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int iterations;
    private final double lastEstimate;
    private final double bracketWidth;
    private final double residual;

    public NonConvergenceException(int iterations, double lastEstimate,
                                   double bracketWidth, double residual) {
        super(String.format(Locale.ROOT,
                "no convergence after %d iterations: last estimate %s, bracket width %s, residual %s",
                iterations, lastEstimate, bracketWidth, residual));
        this.iterations = iterations;
        this.lastEstimate = lastEstimate;
        this.bracketWidth = bracketWidth;
        this.residual = residual;
    }

    /** Iteration budget that was exhausted. */
    public int iterations() {
        return iterations;
    }

    /** Best estimate when the budget ran out. */
    public double lastEstimate() {
        return lastEstimate;
    }

    /** Width of the surviving bracket. */
    public double bracketWidth() {
        return bracketWidth;
    }

    /** {@code f(lastEstimate)}. */
    public double residual() {
        return residual;
    }
}
