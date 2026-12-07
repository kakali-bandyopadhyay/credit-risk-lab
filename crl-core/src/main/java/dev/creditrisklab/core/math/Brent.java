package dev.creditrisklab.core.math;

import java.util.function.DoubleUnaryOperator;

/**
 * Brent's method: inverse quadratic interpolation with a bisection guard.
 *
 * <p>Superlinear in the smooth case (a few evaluations reach machine precision on the
 * CDS bootstrap functions) and still guaranteed to converge because every step is kept
 * inside the current bracket. This is the primary solver. The iteration budget defaults
 * to {@link RootFinder#DEFAULT_MAX_ITERATIONS} and can be lowered for tests or guards.</p>
 */
public final class Brent implements RootFinder {

    /** Difference between 1.0 and the next representable double. */
    private static final double MACHINE_EPSILON = Math.ulp(1.0);

    private final int maxIterations;

    /** Brent with the default iteration budget. */
    public Brent() {
        this(DEFAULT_MAX_ITERATIONS);
    }

    /**
     * @param maxIterations hard cap on Brent steps, at least 1
     * @throws IllegalArgumentException if {@code maxIterations} is below 1
     */
    public Brent(int maxIterations) {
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
        double a = lo;
        double fa = f.applyAsDouble(a);
        double b = hi;
        double fb = f.applyAsDouble(b);
        if (fa == 0.0) {
            return a;
        }
        if (fb == 0.0) {
            return b;
        }
        if ((fa < 0.0) == (fb < 0.0)) {
            throw new NoBracketException(lo, hi, fa, fb);
        }

        double c = a;
        double fc = fa;
        double step = b - a;
        double previousStep = step;

        for (int iteration = 0; iteration < maxIterations; iteration++) {
            if ((fb < 0.0) == (fc < 0.0)) {
                c = a;
                fc = fa;
                step = b - a;
                previousStep = step;
            }
            if (Math.abs(fc) < Math.abs(fb)) {
                // Keep b as the best estimate and c as the previous best.
                a = b;
                b = c;
                c = a;
                fa = fb;
                fb = fc;
                fc = fa;
            }
            double tolerance = 2.0 * MACHINE_EPSILON * Math.abs(b) + 0.25 * DEFAULT_TOLERANCE;
            double halfBracket = 0.5 * (c - b);
            if (Math.abs(halfBracket) <= tolerance || fb == 0.0) {
                return b;
            }
            if (Math.abs(previousStep) >= tolerance && Math.abs(fa) > Math.abs(fb)) {
                // Inverse quadratic interpolation (or secant when a and c coincide).
                double s = fb / fa;
                double p;
                double q;
                if (a == c) {
                    p = 2.0 * halfBracket * s;
                    q = 1.0 - s;
                } else {
                    q = fa / fc;
                    double r = fb / fc;
                    p = s * (2.0 * halfBracket * q * (q - r) - (b - a) * (r - 1.0));
                    q = (q - 1.0) * (r - 1.0) * (s - 1.0);
                }
                if (p > 0.0) {
                    q = -q;
                } else {
                    p = -p;
                }
                if (2.0 * p < Math.min(3.0 * halfBracket * q - Math.abs(tolerance * q),
                        Math.abs(previousStep * q))) {
                    previousStep = step;
                    step = p / q;
                } else {
                    // Interpolation step rejected: fall back to bisection.
                    step = halfBracket;
                    previousStep = halfBracket;
                }
            } else {
                step = halfBracket;
                previousStep = halfBracket;
            }
            a = b;
            fa = fb;
            b += (Math.abs(step) > tolerance) ? step : (halfBracket > 0.0 ? tolerance : -tolerance);
            fb = f.applyAsDouble(b);
        }
        throw new NonConvergenceException(maxIterations, b, Math.abs(c - b), fb);
    }
}
