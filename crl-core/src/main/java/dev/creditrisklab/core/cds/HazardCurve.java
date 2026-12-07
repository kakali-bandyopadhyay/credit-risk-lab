package dev.creditrisklab.core.cds;

import java.util.Arrays;

/**
 * Immutable piecewise-constant hazard curve.
 *
 * <p>Bucket {@code k} applies on {@code (knots[k-1], knots[k]]}, with {@code knots[-1] = 0}:
 * a point exactly on a knot belongs to the bucket that ends there, matching the
 * {@code IF(t <= 1, l1, IF(t <= 3, l2, ...))} switch of the K1 Excel sheet. Beyond the
 * last knot the last hazard is carried forward flat, so a 10Y curve can still answer a
 * question at 10Y + a day.</p>
 *
 * <p>The cumulative hazard is {@code H(t) = sum_k lambda_k * time spent in bucket k up to t}
 * and survival is {@code Q(t) = exp(-H(t))}.</p>
 */
public final class HazardCurve {

    private final double[] knots;
    private final double[] hazards;

    private HazardCurve(double[] knots, double[] hazards) {
        this.knots = knots;
        this.hazards = hazards;
    }

    /**
     * Builds a curve from bucket end points and per-bucket hazards.
     *
     * @param knots   bucket end points in years, strictly increasing and positive
     * @param hazards piecewise-constant hazard for each bucket, finite and non-negative
     * @return an immutable curve
     * @throws IllegalArgumentException if the arrays are null, of different lengths, or invalid
     */
    public static HazardCurve of(double[] knots, double[] hazards) {
        if (knots == null || hazards == null) {
            throw new IllegalArgumentException("knots and hazards are required");
        }
        if (knots.length == 0) {
            throw new IllegalArgumentException("at least one bucket is required");
        }
        if (knots.length != hazards.length) {
            throw new IllegalArgumentException("knots and hazards must have the same length: "
                    + knots.length + " != " + hazards.length);
        }
        double previous = 0.0;
        for (int i = 0; i < knots.length; i++) {
            if (!Double.isFinite(knots[i]) || knots[i] <= previous) {
                throw new IllegalArgumentException(
                        "knots must be finite, positive and strictly increasing: "
                                + Arrays.toString(knots));
            }
            if (!Double.isFinite(hazards[i]) || hazards[i] < 0.0) {
                throw new IllegalArgumentException(
                        "hazards must be finite and non-negative: " + Arrays.toString(hazards));
            }
            previous = knots[i];
        }
        return new HazardCurve(knots.clone(), hazards.clone());
    }

    /** Bucket end points in years (a defensive copy). */
    public double[] knots() {
        return knots.clone();
    }

    /** Per-bucket hazards (a defensive copy). */
    public double[] hazards() {
        return hazards.clone();
    }

    /** Number of buckets. */
    public int buckets() {
        return knots.length;
    }

    /** End of the last bucket in years. */
    public double maturity() {
        return knots[knots.length - 1];
    }

    /**
     * Cumulative hazard {@code H(t)}; zero at or before time zero, flat-extrapolated
     * beyond the last knot.
     */
    public double cumulativeHazard(double t) {
        if (t <= 0.0) {
            return 0.0;
        }
        double total = 0.0;
        double previousKnot = 0.0;
        for (int i = 0; i < knots.length; i++) {
            if (t <= knots[i]) {
                return total + hazards[i] * (t - previousKnot);
            }
            total += hazards[i] * (knots[i] - previousKnot);
            previousKnot = knots[i];
        }
        return total + hazards[hazards.length - 1] * (t - previousKnot);
    }

    /** Survival probability {@code Q(t) = exp(-H(t))}. */
    public double survival(double t) {
        return Math.exp(-cumulativeHazard(t));
    }

    /** Hazard rate of the bucket containing {@code t}; the last bucket applies beyond maturity. */
    public double hazardAt(double t) {
        if (t <= 0.0) {
            return hazards[0];
        }
        for (int i = 0; i < knots.length; i++) {
            if (t <= knots[i]) {
                return hazards[i];
            }
        }
        return hazards[hazards.length - 1];
    }

    @Override
    public String toString() {
        return "HazardCurve{knots=" + Arrays.toString(knots)
                + ", hazards=" + Arrays.toString(hazards) + "}";
    }
}
