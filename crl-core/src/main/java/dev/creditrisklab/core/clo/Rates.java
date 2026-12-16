package dev.creditrisklab.core.clo;

/** Converts annual default and prepayment rates to effective quarterly rates. */
public final class Rates {
    private Rates() { }

    public static double quarterly(double annual) {
        if (!Double.isFinite(annual) || annual < 0 || annual > 1) {
            throw new IllegalArgumentException("annual rate must be between 0 and 1");
        }
        return 1.0 - Math.pow(1.0 - annual, 0.25);
    }
}
