package dev.creditrisklab.core.cds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * Bucket-boundary convention of {@link HazardCurve}: a point exactly on a knot belongs
 * to the bucket that ends there, which is what the Excel {@code IF(t <= 1, ...)} switch
 * does at t = 1, 3, 5, 7 and 10.
 */
class HazardCurveTest {

    private static final HazardCurve CURVE = HazardCurve.of(
            new double[] {1.0, 3.0, 5.0, 7.0, 10.0},
            new double[] {0.02, 0.01, 0.03, 0.0, 0.04});

    @Test
    void survivalAtTimeZeroIsOne() {
        assertEquals(1.0, CURVE.survival(0.0));
    }

    @Test
    void knotBelongsToTheBucketThatEndsThere() {
        assertEquals(Math.exp(-0.02), CURVE.survival(1.0), 1e-15);
        assertEquals(Math.exp(-(0.02 + 2 * 0.01)), CURVE.survival(3.0), 1e-15);
    }

    @Test
    void cumulativeHazardAddsWholeBuckets() {
        assertEquals(0.02 + 2 * 0.01 + 2 * 0.03, CURVE.cumulativeHazard(5.0), 1e-15);
    }

    @Test
    void lastHazardIsCarriedBeyondMaturity() {
        double hazardToTen = 0.02 + 2 * 0.01 + 2 * 0.03 + 2 * 0.0 + 3 * 0.04;

        assertEquals(Math.exp(-(hazardToTen + 0.04)), CURVE.survival(11.0), 1e-15);
    }

    @Test
    void knotsAndHazardsAreDefensiveCopies() {
        double[] knots = CURVE.knots();
        double[] hazards = CURVE.hazards();
        knots[0] = 99.0;
        hazards[0] = 99.0;

        assertEquals(1.0, CURVE.knots()[0]);
        assertEquals(0.02, CURVE.hazards()[0]);
    }

    @Test
    void rejectsInvalidCurves() {
        assertThrows(IllegalArgumentException.class,
                () -> HazardCurve.of(new double[] {1.0, 0.5}, new double[] {0.1, 0.1}));
        assertThrows(IllegalArgumentException.class,
                () -> HazardCurve.of(new double[] {1.0}, new double[] {-0.1}));
        assertThrows(IllegalArgumentException.class,
                () -> HazardCurve.of(new double[] {1.0}, new double[] {0.1, 0.2}));
        assertThrows(IllegalArgumentException.class,
                () -> HazardCurve.of(new double[0], new double[0]));
    }
}
