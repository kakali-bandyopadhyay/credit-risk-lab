package dev.creditrisklab.core.math;

import java.util.function.DoubleUnaryOperator;

/**
 * Bisection root finder: halves the bracket until it is narrower than the tolerance.
 *
 * <p>Slow but unconditional - once a sign change is established it always converges,
 * at one bit of accuracy per iteration. Kept as the documented fallback to
 * {@link Brent}. The iteration budget defaults to {@link RootFinder#DEFAULT_MAX_ITERATIONS}
 * and can be lowered for tests or guards.</p>
 */
public final class Bisection implements RootFinder {

    private final int maxIterations;

    /** Bisection with the default iteration budget. */
    public Bisection() {
        this(DEFAULT_MAX_ITERATIONS);
    }

    /**
     * @param maxIterations hard cap on bisection steps, at least 1
     * @throws IllegalArgumentException if {@code maxIterations} is below 1
     */
    public Bisection(int maxIterations) {
        if (maxIterations < 1) {
            throw new IllegalArgumentException("maxIterations must be at least 1: " + maxIterations);
        }
        this.maxIterations = maxIterations;
    }

    @Override
    public double solve(DoubleUnaryOperator f, double lo, double hi) {
        if (!(lo < hi)) {
            throw new IllegalArgumentException("lo must be strictly below hi: lo=" + lo + ", hi=" + hi);
        }
        double fLo = f.applyAsDouble(lo);
        double fHi = f.applyAsDouble(hi);
        if (fLo == 0.0) {
            return lo;
        }
        if (fHi == 0.0) {
            return hi;
        }
        if ((fLo < 0.0) == (fHi < 0.0)) {
            throw new NoBracketException(lo, hi, fLo, fHi);
        }

        boolean loIsNegative = fLo < 0.0;
        double left = lo;
        double right = hi;
        double mid = left + (right - left) * 0.5;
        double fMid = Double.NaN;
        for (int iteration = 0; iteration < maxIterations; iteration++) {
            mid = left + (right - left) * 0.5;
            fMid = f.applyAsDouble(mid);
            if (fMid == 0.0) {
                return mid;
            }
            if ((fMid < 0.0) == loIsNegative) {
                left = mid;
            } else {
                right = mid;
            }
            if (right - left <= DEFAULT_TOLERANCE * Math.max(1.0, Math.abs(mid))) {
                return mid;
            }
        }
        throw new NonConvergenceException(maxIterations, mid, right - left, fMid);
    }
}
