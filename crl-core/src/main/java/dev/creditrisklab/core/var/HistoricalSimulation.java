package dev.creditrisklab.core.var;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;

/** Pure historical-simulation estimators and Kupiec backtest helpers. */
public final class HistoricalSimulation {
    private HistoricalSimulation() {}

    /** Returns the 1-based tail count for confidence level alpha. */
    public static int tailCount(int n, double alpha) {
        if (n < 1 || !Double.isFinite(alpha) || alpha <= 0.0 || alpha >= 1.0) {
            throw new IllegalArgumentException("n must be positive and alpha must be in (0, 1)");
        }
        return BigDecimal.valueOf(n).multiply(BigDecimal.ONE.subtract(BigDecimal.valueOf(alpha)))
                .setScale(0, RoundingMode.CEILING).intValueExact();
    }

    /** Descending-loss order statistic, where k=1 is the largest loss. */
    public static double valueAtRisk(double[] losses, double alpha) {
        double[] sorted = sorted(losses);
        return sorted[tailCount(sorted.length, alpha) - 1];
    }

    /** Mean of the largest k losses under the specified confidence level. */
    public static double expectedShortfall(double[] losses, double alpha) {
        double[] sorted = sorted(losses);
        int k = tailCount(sorted.length, alpha);
        return Arrays.stream(sorted, 0, k).average().orElseThrow();
    }

    /** Kupiec proportion-of-failures likelihood ratio, with 0 log 0 defined as zero. */
    public static double kupiecLikelihoodRatio(int exceptions, int observations, double expectedRate) {
        if (observations < 1 || exceptions < 0 || exceptions > observations
                || !Double.isFinite(expectedRate) || expectedRate <= 0.0 || expectedRate >= 1.0) {
            throw new IllegalArgumentException("invalid Kupiec inputs");
        }
        double x = exceptions;
        double t = observations;
        double logNull = (t - x) * Math.log1p(-expectedRate) + x * Math.log(expectedRate);
        double observedRate = x / t;
        double logAlt = (t - x) * logOrZero(1.0 - observedRate) + x * logOrZero(observedRate);
        return Math.max(0.0, -2.0 * (logNull - logAlt));
    }

    public static int trafficLight(int exceptions) {
        if (exceptions < 0) throw new IllegalArgumentException("exceptions must be non-negative");
        return exceptions <= 4 ? 0 : exceptions <= 9 ? 1 : 2;
    }

    private static double logOrZero(double value) { return value == 0.0 ? 0.0 : Math.log(value); }

    private static double[] sorted(double[] losses) {
        if (losses == null || losses.length == 0) throw new IllegalArgumentException("losses are required");
        double[] sorted = losses.clone();
        for (double loss : sorted) if (!Double.isFinite(loss)) throw new IllegalArgumentException("losses must be finite");
        Arrays.sort(sorted);
        for (int i = 0, j = sorted.length - 1; i < j; i++, j--) {
            double value = sorted[i]; sorted[i] = sorted[j]; sorted[j] = value;
        }
        return sorted;
    }
}
