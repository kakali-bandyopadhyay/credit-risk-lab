package dev.creditrisklab.core.cds;

/**
 * CDS leg pricing on the v0.1 conventions (Spec section 5, K1; identical to the
 * formulas behind {@code K1_fixtures.xlsx}).
 *
 * <ul>
 *   <li>Discounting: {@code D(t) = exp(-r t)}, flat continuously-compounded {@code r}.</li>
 *   <li>Premium leg: quarterly, accrual fraction {@code alpha = 0.25}. Each quarter pays
 *       {@code alpha * D(t_i) * Q(t_i)} plus accrual on default
 *       {@code (alpha/2) * D(t_i) * (Q(t_i-1) - Q(t_i))}.</li>
 *   <li>Protection leg: monthly grid, {@code (1-R) * sum D(mid_j) * (Q(t_j-1) - Q(t_j))}
 *       with {@code mid_j = (j - 0.5)/12}.</li>
 * </ul>
 *
 * <p>Par spread is {@code protection / rpv01}; the bootstrap drives it to each quote.</p>
 */
public final class CdsLegs {

    /** Premium accrual fraction per quarter (ACT/360, quarterly). */
    public static final double ACCRUAL_FRACTION = 0.25;

    private static final double ACCRUAL_ON_DEFAULT_WEIGHT = ACCRUAL_FRACTION / 2.0;

    private CdsLegs() {
    }

    /**
     * Risky present value of 1 bp (well, 1 unit of spread) of premium plus accrual.
     *
     * @param curve hazard curve; must not be null
     * @param tenor maturity in years, a whole number of quarters
     * @param rate  flat continuously-compounded discount rate
     * @return {@code RPV01(T)}
     */
    public static double rpv01(HazardCurve curve, double tenor, double rate) {
        requireCurve(curve);
        requireTenor(tenor);
        requireFinite(rate, "rate");

        int quarters = (int) Math.round(4.0 * tenor);
        double sum = 0.0;
        for (int i = 1; i <= quarters; i++) {
            double t = i * ACCRUAL_FRACTION;
            double survival = curve.survival(t);
            double survivalPrevious = curve.survival(t - ACCRUAL_FRACTION);
            double discount = Math.exp(-rate * t);
            sum += ACCRUAL_FRACTION * discount * survival
                    + ACCRUAL_ON_DEFAULT_WEIGHT * discount * (survivalPrevious - survival);
        }
        return sum;
    }

    /**
     * Present value of the protection leg for 1 unit of notional.
     *
     * @param curve    hazard curve; must not be null
     * @param tenor    maturity in years, a whole number of quarters
     * @param rate     flat continuously-compounded discount rate
     * @param recovery recovery rate in {@code [0, 1]}
     * @return {@code (1 - recovery) * sum_j D(mid_j) * (Q(t_j-1) - Q(t_j))}
     */
    public static double protection(HazardCurve curve, double tenor, double rate, double recovery) {
        requireCurve(curve);
        requireTenor(tenor);
        requireFinite(rate, "rate");
        if (!Double.isFinite(recovery) || recovery < 0.0 || recovery > 1.0) {
            throw new IllegalArgumentException("recovery must be in [0, 1]: " + recovery);
        }

        int months = (int) Math.round(12.0 * tenor);
        double lossGivenDefault = 1.0 - recovery;
        double sum = 0.0;
        for (int j = 1; j <= months; j++) {
            double t = j / 12.0;
            double mid = (j - 0.5) / 12.0;
            double survival = curve.survival(t);
            double survivalPrevious = curve.survival((j - 1) / 12.0);
            sum += Math.exp(-rate * mid) * (survivalPrevious - survival);
        }
        return lossGivenDefault * sum;
    }

    private static void requireCurve(HazardCurve curve) {
        if (curve == null) {
            throw new IllegalArgumentException("curve is required");
        }
    }

    private static void requireTenor(double tenor) {
        requireFinite(tenor, "tenor");
        if (tenor <= 0.0) {
            throw new IllegalArgumentException("tenor must be positive: " + tenor);
        }
        double quarters = 4.0 * tenor;
        if (Math.abs(quarters - Math.round(quarters)) > 1e-9) {
            throw new IllegalArgumentException(
                    "tenor must be a whole number of quarters: " + tenor);
        }
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite: " + value);
        }
    }
}
