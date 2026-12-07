package dev.creditrisklab.core.math;

import java.util.function.DoubleUnaryOperator;

/**
 * Strategy for finding a root of a scalar function inside a bracketing interval.
 *
 * <p>The two shipped implementations, {@link Bisection} and {@link Brent}, both use
 * {@link #DEFAULT_TOLERANCE} and default to {@link #DEFAULT_MAX_ITERATIONS}; each also
 * has a constructor that lowers the iteration budget (useful for guards and tests).
 * A caller that needs a different accuracy should wrap the solver rather than
 * reimplement it.</p>
 */
public interface RootFinder {

    /** Requested accuracy on the root, in years of hazard or basis points as applicable. */
    double DEFAULT_TOLERANCE = 1e-12;

    /** Hard cap on iterations so a non-converging bracket can never hang a request. */
    int DEFAULT_MAX_ITERATIONS = 100;

    /**
     * Solves {@code f(x) = 0} on the closed interval {@code [lo, hi]}.
     *
     * @param f  function to solve; must be continuous on the interval
     * @param lo lower bracket bound
     * @param hi upper bracket bound
     * @return a point of {@code [lo, hi]} within {@link #DEFAULT_TOLERANCE} of a root
     * @throws NoBracketException     if {@code f(lo)} and {@code f(hi)} do not have opposite signs
     * @throws NonConvergenceException if the iteration budget is exhausted before the
     *                                bracket closes to the tolerance
     * @throws IllegalArgumentException if {@code lo} is not strictly below {@code hi}
     */
    double solve(DoubleUnaryOperator f, double lo, double hi);
}
