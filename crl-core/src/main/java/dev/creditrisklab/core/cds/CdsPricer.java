package dev.creditrisklab.core.cds;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CDS pricing and risk measures on the v0.1 model: MTM, RPV01, parallel and bucketed
 * CS01, and jump-to-default.
 *
 * <p>Conventions (Spec section 5, K1): the position is worth
 * {@code V = side * N * (s_par(T) - c) * RPV01(T)}, so a buyer's P&amp;L rises when the
 * par spread widens. CS01 is a full revaluation of the curve, not a first-order
 * approximation: parallel CS01 bumps every quote by 1 bp and rebuilds the curve;
 * bucketed CS01 bumps one tenor at a time. JTD is
 * {@code side * N * (1 - R) - V}, which for a buyer is {@code N * (1 - R) - V} and for a
 * seller the exact negative of that.</p>
 */
public final class CdsPricer {

    /** Default flat continuously-compounded discount rate (Spec section 5, K1). */
    public static final double DEFAULT_RATE = 0.04;

    /** Default recovery rate (Spec section 5, K1). */
    public static final double DEFAULT_RECOVERY = 0.4;

    /** One basis point as a decimal spread. */
    public static final double ONE_BASIS_POINT = 1e-4;

    private final double rate;
    private final double recovery;
    private final CdsBootstrapper bootstrapper;

    /** Pricer at the model defaults (4% continuous, 40% recovery) with a Brent bootstrapper. */
    public CdsPricer() {
        this(DEFAULT_RATE, DEFAULT_RECOVERY);
    }

    public CdsPricer(double rate, double recovery) {
        this(rate, recovery, new CdsBootstrapper());
    }

    /**
     * @param rate         flat continuously-compounded discount rate
     * @param recovery     recovery rate in {@code [0, 1]}
     * @param bootstrapper bootstrapper used to rebuild curves for CS01
     */
    public CdsPricer(double rate, double recovery, CdsBootstrapper bootstrapper) {
        if (!Double.isFinite(rate)) {
            throw new IllegalArgumentException("rate must be finite: " + rate);
        }
        if (!Double.isFinite(recovery) || recovery < 0.0 || recovery > 1.0) {
            throw new IllegalArgumentException("recovery must be in [0, 1]: " + recovery);
        }
        if (bootstrapper == null) {
            throw new IllegalArgumentException("bootstrapper is required");
        }
        this.rate = rate;
        this.recovery = recovery;
        this.bootstrapper = bootstrapper;
    }

    public double rate() {
        return rate;
    }

    public double recovery() {
        return recovery;
    }

    /** Bootstraps the curve implied by these par quotes. */
    public HazardCurve curve(List<CdsQuote> quotes) {
        return bootstrapper.bootstrap(quotes, rate, recovery);
    }

    /** Par spread at {@code tenor}, as a decimal. */
    public double parSpread(HazardCurve curve, double tenor) {
        requireCurve(curve);
        return CdsLegs.protection(curve, tenor, rate, recovery) / CdsLegs.rpv01(curve, tenor, rate);
    }

    /** Risky present value of one unit of premium at {@code tenor}. */
    public double rpv01(HazardCurve curve, double tenor) {
        requireCurve(curve);
        return CdsLegs.rpv01(curve, tenor, rate);
    }

    /** Mark-to-market of the position: {@code side * N * (s_par(T) - c) * RPV01(T)}. */
    public double mtm(HazardCurve curve, CdsPosition position) {
        requireCurve(curve);
        requirePosition(position);
        if (position.tenorYears() > curve.maturity()) {
            throw new IllegalArgumentException("position tenor " + position.tenorYears()
                    + " is beyond the curve's last tenor " + curve.maturity());
        }
        double tenor = position.tenorYears();
        return position.side().sign() * position.notional()
                * (parSpread(curve, tenor) - position.couponDecimal())
                * CdsLegs.rpv01(curve, tenor, rate);
    }

    /**
     * Jump-to-default for the position: {@code side * N * (1 - R) - V}. A buyer's JTD is
     * positive when the position is worth less than the protection it would collect.
     */
    public double jtd(HazardCurve curve, CdsPosition position) {
        requireCurve(curve);
        requirePosition(position);
        return position.side().sign() * position.notional() * (1.0 - recovery)
                - mtm(curve, position);
    }

    /**
     * Parallel CS01: value with every quote 1 bp wider, curve rebuilt, less the base
     * value. Positive for a protection buyer.
     */
    public double cs01Parallel(List<CdsQuote> quotes, CdsPosition position) {
        requirePosition(position);
        double base = mtm(curve(quotes), position);
        double bumped = mtm(curve(shift(quotes, ONE_BASIS_POINT)), position);
        return bumped - base;
    }

    /**
     * Bucketed CS01: the base value less by the value after bumping one tenor at a time by
     * 1 bp and rebuilding the curve, keyed by tenor in ascending order.
     */
    public Map<Double, Double> cs01Bucketed(List<CdsQuote> quotes, CdsPosition position) {
        requirePosition(position);
        List<CdsQuote> ordered = new ArrayList<>(quotes);
        ordered.sort(Comparator.comparingDouble(CdsQuote::tenorYears));
        double base = mtm(curve(ordered), position);

        Map<Double, Double> byTenor = new LinkedHashMap<>();
        for (int k = 0; k < ordered.size(); k++) {
            List<CdsQuote> bumped = new ArrayList<>(ordered);
            CdsQuote quote = bumped.get(k);
            bumped.set(k, new CdsQuote(quote.tenorYears(),
                    quote.spreadDecimal() + ONE_BASIS_POINT));
            byTenor.put(quote.tenorYears(), mtm(curve(bumped), position) - base);
        }
        return byTenor;
    }

    private static List<CdsQuote> shift(List<CdsQuote> quotes, double spreadShift) {
        List<CdsQuote> shifted = new ArrayList<>();
        for (CdsQuote quote : quotes) {
            shifted.add(new CdsQuote(quote.tenorYears(),
                    quote.spreadDecimal() + spreadShift));
        }
        return shifted;
    }

    private static void requireCurve(HazardCurve curve) {
        if (curve == null) {
            throw new IllegalArgumentException("curve is required");
        }
    }

    private static void requirePosition(CdsPosition position) {
        if (position == null) {
            throw new IllegalArgumentException("position is required");
        }
    }
}
