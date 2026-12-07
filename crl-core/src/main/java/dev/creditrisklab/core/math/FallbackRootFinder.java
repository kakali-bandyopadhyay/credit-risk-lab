package dev.creditrisklab.core.math;

import java.util.function.DoubleUnaryOperator;

/**
 * Root finder that runs a primary solver and falls back to a second one when the primary
 * exhausts its iteration budget.
 *
 * <p>Only {@link NonConvergenceException} triggers the fallback. A bracket without a sign
 * change ({@link NoBracketException}) is a caller error and propagates unchanged, as does
 * a {@link NonConvergenceException} raised by the fallback itself.</p>
 */
public final class FallbackRootFinder implements RootFinder {

    private final RootFinder primary;
    private final RootFinder fallback;

    /**
     * @param primary  solver tried first
     * @param fallback solver used when the primary does not converge
     * @throws IllegalArgumentException if either solver is null
     */
    public FallbackRootFinder(RootFinder primary, RootFinder fallback) {
        if (primary == null || fallback == null) {
            throw new IllegalArgumentException("primary and fallback are required");
        }
        this.primary = primary;
        this.fallback = fallback;
    }

    @Override
    public double solve(DoubleUnaryOperator f, double lo, double hi) {
        try {
            return primary.solve(f, lo, hi);
        } catch (NonConvergenceException e) {
            return fallback.solve(f, lo, hi);
        }
    }
}
