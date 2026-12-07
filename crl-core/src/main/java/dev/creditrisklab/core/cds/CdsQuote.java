package dev.creditrisklab.core.cds;

/**
 * A par CDS quote: the tenor in years and the par spread as a decimal
 * (100 bp = 0.01), exactly as the fixtures store it.
 *
 * @param tenorYears    tenor of the quote in years, strictly positive
 * @param spreadDecimal par spread as a decimal, zero or positive
 */
public record CdsQuote(double tenorYears, double spreadDecimal) {

    public CdsQuote {
        if (!Double.isFinite(tenorYears) || tenorYears <= 0.0) {
            throw new IllegalArgumentException(
                    "tenorYears must be finite and positive: " + tenorYears);
        }
        if (!Double.isFinite(spreadDecimal) || spreadDecimal < 0.0) {
            throw new IllegalArgumentException(
                    "spreadDecimal must be finite and non-negative: " + spreadDecimal);
        }
    }

    /** The par spread in basis points, for display and fixture comparisons. */
    public double spreadBp() {
        return spreadDecimal * 1e4;
    }
}
