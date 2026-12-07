package dev.creditrisklab.core.cds;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Oracle test for the two pricing legs: the C1 rows of {@code k1_expected.csv} come from
 * the Excel fixture (sheet C1: {@code lambda_1 = 0.02} typed by hand, no Goal Seek), so
 * Java must reproduce them to 1e-10.
 *
 * <p>The fixture is read from the repository {@code fixtures} folder through the test
 * resources configured in {@code crl-core/pom.xml}; there is one copy, not a duplicate.</p>
 */
class CdsLegsTest {

    private static final K1Fixture FIXTURE = K1Fixture.get();
    private static final double RATE = 0.04;
    private static final double RECOVERY = 0.4;
    private static final double TENOR_1Y = 1.0;

    /** Sheet C1: 1Y bucket hazard 0.02 typed, all later buckets zero. */
    private static final HazardCurve C1_CURVE = HazardCurve.of(
            new double[] {1.0, 3.0, 5.0, 7.0, 10.0},
            new double[] {0.02, 0.0, 0.0, 0.0, 0.0});

    @Test
    void rpv01MatchesTheExcelSheet() {
        K1Fixture.Row row = FIXTURE.row("C1", "rpv01", TENOR_1Y);

        assertEquals(row.value(), CdsLegs.rpv01(C1_CURVE, TENOR_1Y, RATE),
                row.toleranceValue(), "C1 RPV01(1Y)");
    }

    @Test
    void protectionMatchesTheExcelSheet() {
        K1Fixture.Row row = FIXTURE.row("C1", "protection", TENOR_1Y);

        assertEquals(row.value(), CdsLegs.protection(C1_CURVE, TENOR_1Y, RATE, RECOVERY),
                row.toleranceValue(), "C1 protection(1Y)");
    }

    @Test
    void parSpreadMatchesTheExcelSheet() {
        K1Fixture.Row row = FIXTURE.row("C1", "par", TENOR_1Y);
        double par = CdsLegs.protection(C1_CURVE, TENOR_1Y, RATE, RECOVERY)
                / CdsLegs.rpv01(C1_CURVE, TENOR_1Y, RATE);

        assertEquals(row.value(), par, row.toleranceValue(), "C1 par(1Y)");
    }

    @Test
    void c1ToleranceIsTheDocumentedOne() {
        for (String quantity : new String[] {"rpv01", "protection", "par"}) {
            assertEquals(1e-10, FIXTURE.tolerance("C1", quantity, TENOR_1Y), 0.0,
                    "C1 " + quantity + " tolerance in the fixture");
        }
    }
}
