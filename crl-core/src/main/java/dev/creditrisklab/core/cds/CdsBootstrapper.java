package dev.creditrisklab.core.cds;

import dev.creditrisklab.core.math.Bisection;
import dev.creditrisklab.core.math.Brent;
import dev.creditrisklab.core.math.FallbackRootFinder;
import dev.creditrisklab.core.math.RootFinder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

/**
 * Bootstraps a piecewise-constant hazard curve from par CDS quotes, one bucket at a time.
 *
 * <p>Bucket {@code k} covers {@code (T(k-1), T(k)]} where the {@code T(k)} are the quote
 * tenors in ascending order. For each tenor in turn, with the earlier hazards fixed, the
 * bucket hazard is the root of {@code f(lambda) = s_model(T_k; lambda) - s_quote(T_k)} on
 * {@code [0, 5]}. Because later buckets cannot affect an earlier tenor, one ascending pass
 * is enough.</p>
 *
 * <p>{@code f} is increasing in {@code lambda} on the domain, so a sign change at the two
 * ends is exactly the existence test of the spec. If {@code f(0) > 0} the quote needs a
 * negative forward hazard ({@link HazardOutOfRangeException.Side#LOW}); if {@code f(5) < 0}
 * it needs more than the hazard cap ({@link HazardOutOfRangeException.Side#HIGH}). Both
 * cases raise {@link HazardOutOfRangeException} carrying {@code (tenor, side, f(0), f(5))}.</p>
 *
 * <p>The default solver is Brent, with bisection as the fallback when Brent's iteration
 * budget runs out.</p>
 */
public final class CdsBootstrapper {

    /** Highest bucket hazard the model will consider; quotes needing more raise HIGH. */
    public static final double MAX_HAZARD = 5.0;

    private final RootFinder rootFinder;

    /** Bootstrapper using Brent's method, with bisection as the fallback. */
    public CdsBootstrapper() {
        this(new FallbackRootFinder(new Brent(), new Bisection()));
    }

    /**
     * @param rootFinder solver used for every bucket
     * @throws IllegalArgumentException if {@code rootFinder} is null
     */
    public CdsBootstrapper(RootFinder rootFinder) {
        if (rootFinder == null) {
            throw new IllegalArgumentException("rootFinder is required");
        }
        this.rootFinder = rootFinder;
    }

    /**
     * Bootstraps a curve from par quotes and returns the immutable hazard curve.
     *
     * @param quotes   par quotes; sorted by tenor internally, tenors must be distinct
     * @param rate     flat continuously-compounded discount rate
     * @param recovery recovery rate in {@code [0, 1]}
     * @return the bootstrapped curve, with one bucket per quote
     * @throws HazardOutOfRangeException if a quote cannot be met by a hazard in {@code [0, 5]}
     * @throws IllegalArgumentException  if the quotes are empty, null, or share a tenor
     */
    public HazardCurve bootstrap(List<CdsQuote> quotes, double rate, double recovery) {
        List<CdsQuote> ordered = requireQuotes(quotes);
        int buckets = ordered.size();
        double[] tenors = new double[buckets];
        for (int k = 0; k < buckets; k++) {
            tenors[k] = ordered.get(k).tenorYears();
        }

        double[] hazards = new double[buckets];
        for (int k = 0; k < buckets; k++) {
            hazards[k] = solveBucket(ordered, tenors, hazards, k, rate, recovery);
        }
        return HazardCurve.of(tenors, hazards);
    }

    private double solveBucket(List<CdsQuote> quotes, double[] tenors, double[] hazards,
                               int bucket, double rate, double recovery) {
        double tenor = tenors[bucket];
        double quote = quotes.get(bucket).spreadDecimal();
        DoubleUnaryOperator residual = candidate -> {
            double[] trial = hazards.clone();
            // The solvers keep their bracket inside [0, 5]; the clamp is a float guard,
            // not an extra constraint.
            trial[bucket] = Math.min(MAX_HAZARD, Math.max(0.0, candidate));
            return parSpread(HazardCurve.of(tenors, trial), tenor, rate, recovery) - quote;
        };

        double atZero = residual.applyAsDouble(0.0);
        double atCap = residual.applyAsDouble(MAX_HAZARD);
        if (atZero > 0.0) {
            throw new HazardOutOfRangeException(
                    tenor, HazardOutOfRangeException.Side.LOW, atZero, atCap);
        }
        if (atCap < 0.0) {
            throw new HazardOutOfRangeException(
                    tenor, HazardOutOfRangeException.Side.HIGH, atZero, atCap);
        }
        if (atZero == 0.0) {
            return 0.0;
        }
        if (atCap == 0.0) {
            return MAX_HAZARD;
        }
        return rootFinder.solve(residual, 0.0, MAX_HAZARD);
    }

    private static double parSpread(HazardCurve curve, double tenor, double rate, double recovery) {
        return CdsLegs.protection(curve, tenor, rate, recovery) / CdsLegs.rpv01(curve, tenor, rate);
    }

    private static List<CdsQuote> requireQuotes(List<CdsQuote> quotes) {
        if (quotes == null || quotes.isEmpty()) {
            throw new IllegalArgumentException("at least one quote is required");
        }
        List<CdsQuote> ordered = new ArrayList<>(quotes);
        for (CdsQuote quote : ordered) {
            if (quote == null) {
                throw new IllegalArgumentException("quotes must not contain null");
            }
        }
        ordered.sort(Comparator.comparingDouble(CdsQuote::tenorYears));
        for (int k = 1; k < ordered.size(); k++) {
            if (ordered.get(k).tenorYears() == ordered.get(k - 1).tenorYears()) {
                throw new IllegalArgumentException(
                        "duplicate tenor: " + ordered.get(k).tenorYears());
            }
        }
        return ordered;
    }
}
