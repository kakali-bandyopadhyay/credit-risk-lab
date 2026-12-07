package dev.creditrisklab.core.cds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.creditrisklab.core.math.Bisection;
import dev.creditrisklab.core.math.Brent;
import dev.creditrisklab.core.math.FallbackRootFinder;
import dev.creditrisklab.core.math.NonConvergenceException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Oracle tests for the bootstrap: cases C2, C3, C5, C6, C7a and C7b of
 * {@code k1_expected.csv}, which was produced in Excel first (K1_fixtures.xlsx).
 */
class CdsBootstrapperTest {

    private static final K1Fixture FIXTURE = K1Fixture.get();
    private static final double RATE = CdsPricer.DEFAULT_RATE;
    private static final double RECOVERY = CdsPricer.DEFAULT_RECOVERY;
    private static final double[] TENORS = {1.0, 3.0, 5.0, 7.0, 10.0};
    private static final CdsBootstrapper BOOTSTRAPPER = new CdsBootstrapper();

    @Test
    void bootstrapsTheNormalCurve() {
        List<CdsQuote> quotes = quotes(50, 70, 90, 100, 110);
        HazardCurve curve = BOOTSTRAPPER.bootstrap(quotes, RATE, RECOVERY);

        double[] hazards = curve.hazards();
        for (int i = 0; i < TENORS.length; i++) {
            double tenor = TENORS[i];
            assertEquals(FIXTURE.value("C2", "lambda", tenor), hazards[i],
                    FIXTURE.tolerance("C2", "lambda", tenor), "C2 lambda " + label(tenor));
            assertEquals(FIXTURE.value("C2", "survival", tenor), curve.survival(tenor),
                    FIXTURE.tolerance("C2", "survival", tenor), "C2 Q " + label(tenor));
            assertEquals(quotes.get(i).spreadDecimal(), parSpread(curve, tenor), 1e-9,
                    "C2 reprice " + label(tenor));
        }
    }

    @Test
    void matchesTheCreditTriangleAtFlatOneHundredBasisPoints() {
        HazardCurve curve = BOOTSTRAPPER.bootstrap(quotes(100, 100, 100, 100, 100), RATE, RECOVERY);
        double triangle = 0.01 / (1.0 - RECOVERY);

        for (double hazard : curve.hazards()) {
            assertEquals(triangle, hazard, triangle * 0.01,
                    "flat 100 bp hazard within 1% of s/(1-R)");
        }
        assertEquals(FIXTURE.value("C3", "lambda", 5.0), curve.hazards()[2],
                FIXTURE.tolerance("C3", "lambda", 5.0), "C3 lambda 5Y");
    }

    @Test
    void bootstrapsTheInvertedCurve() {
        List<CdsQuote> quotes = quotes(500, 400, 300, 280, 250);
        HazardCurve curve = BOOTSTRAPPER.bootstrap(quotes, RATE, RECOVERY);

        double[] hazards = curve.hazards();
        for (int i = 0; i < TENORS.length; i++) {
            double tenor = TENORS[i];
            assertTrue(hazards[i] >= 0.0, "C5 hazard must be non-negative at " + label(tenor));
            assertEquals(FIXTURE.value("C5", "lambda", tenor), hazards[i],
                    FIXTURE.tolerance("C5", "lambda", tenor), "C5 lambda " + label(tenor));
            assertEquals(quotes.get(i).spreadDecimal(), parSpread(curve, tenor), 1e-9,
                    "C5 reprice " + label(tenor));
        }

        double previous = curve.survival(0.0);
        for (double t = 0.25; t <= curve.maturity() + 1e-9; t += 0.25) {
            double survival = curve.survival(t);
            assertTrue(survival < previous, "C5 survival must decrease at t=" + t);
            previous = survival;
        }
    }

    @Test
    void reportsLowWhenEvenZeroHazardOverpricesTheQuote() {
        HazardOutOfRangeException thrown = assertThrows(HazardOutOfRangeException.class,
                () -> BOOTSTRAPPER.bootstrap(quotes(100, 20, 20, 20, 20), RATE, RECOVERY));

        assertEquals(3.0, thrown.tenor(), 0.0, "C6 failing tenor");
        assertEquals(HazardOutOfRangeException.Side.LOW, thrown.side(), "C6 side");
        assertEquals(FIXTURE.text("C6", "exception", 3.0), thrown.side().name(),
                "C6 exception text in the fixture");
        assertEquals(FIXTURE.value("C6", "error_bp", 3.0), thrown.fAtZero() * 1e4, 1e-6,
                "C6 3Y error in bp at lambda = 0");
        assertTrue(thrown.fAtZero() > 0.0, "LOW means f(0) is positive");

        HazardCurve firstBucket = BOOTSTRAPPER.bootstrap(
                List.of(new CdsQuote(1.0, 0.01)), RATE, RECOVERY);
        assertEquals(FIXTURE.value("C6", "lambda", 1.0), firstBucket.hazards()[0],
                FIXTURE.tolerance("C6", "lambda", 1.0), "C6 1Y hazard");
    }

    @Test
    void bootstrapsTheUpperEdgeCurve() {
        List<CdsQuote> quotes = quotes(1, 4500, 4500, 4500, 4500);
        HazardCurve curve = BOOTSTRAPPER.bootstrap(quotes, RATE, RECOVERY);

        double[] hazards = curve.hazards();
        for (int i = 0; i < TENORS.length; i++) {
            double tenor = TENORS[i];
            assertEquals(FIXTURE.value("C7a", "lambda", tenor), hazards[i],
                    FIXTURE.tolerance("C7a", "lambda", tenor), "C7a lambda " + label(tenor));
            assertEquals(quotes.get(i).spreadDecimal(), parSpread(curve, tenor), 1e-9,
                    "C7a reprice " + label(tenor));
        }
        assertTrue(hazards[1] > 2.0 && hazards[1] < 5.0, "C7a 3Y hazard must lie between 2 and 5");
    }

    @Test
    void reportsHighWhenTheHazardCapStillUnderpricesTheQuote() {
        HazardOutOfRangeException thrown = assertThrows(HazardOutOfRangeException.class,
                () -> BOOTSTRAPPER.bootstrap(quotes(1, 5000, 5000, 5000, 5000), RATE, RECOVERY));

        assertEquals(3.0, thrown.tenor(), 0.0, "C7b failing tenor");
        assertEquals(HazardOutOfRangeException.Side.HIGH, thrown.side(), "C7b side");
        assertEquals(FIXTURE.text("C7b", "exception", 3.0), thrown.side().name(),
                "C7b exception text in the fixture");
        assertEquals(FIXTURE.value("C7b", "error_bp", 3.0), thrown.fAtCap() * 1e4, 1e-6,
                "C7b 3Y error in bp at lambda = 5");
        assertTrue(thrown.fAtCap() < 0.0, "HIGH means f(5) is negative");
    }

    @Test
    void fallsBackToBisectionWhenBrentGivesUp() {
        List<CdsQuote> quotes = quotes(50, 70, 90, 100, 110);
        CdsBootstrapper bootstrapper = new CdsBootstrapper(
                new FallbackRootFinder(new Brent(1), new Bisection()));

        HazardCurve curve = bootstrapper.bootstrap(quotes, RATE, RECOVERY);
        double[] hazards = curve.hazards();
        for (int i = 0; i < TENORS.length; i++) {
            double tenor = TENORS[i];
            assertEquals(FIXTURE.value("C2", "lambda", tenor), hazards[i],
                    FIXTURE.tolerance("C2", "lambda", tenor), "C2 lambda " + label(tenor));
        }
    }

    @Test
    void throwsWhenBothSolversGiveUp() {
        List<CdsQuote> quotes = quotes(50, 70, 90, 100, 110);
        CdsBootstrapper bootstrapper = new CdsBootstrapper(
                new FallbackRootFinder(new Brent(1), new Bisection(1)));

        assertThrows(NonConvergenceException.class,
                () -> bootstrapper.bootstrap(quotes, RATE, RECOVERY));
    }

    @Test
    void rejectsDuplicateTenor() {
        List<CdsQuote> quotes = List.of(new CdsQuote(5.0, 0.009), new CdsQuote(5.0, 0.01));

        assertThrows(IllegalArgumentException.class,
                () -> BOOTSTRAPPER.bootstrap(quotes, RATE, RECOVERY));
    }

    private static List<CdsQuote> quotes(double... spreadsBp) {
        List<CdsQuote> quotes = new ArrayList<>();
        for (int i = 0; i < spreadsBp.length; i++) {
            quotes.add(new CdsQuote(TENORS[i], spreadsBp[i] / 1e4));
        }
        return quotes;
    }

    private static double parSpread(HazardCurve curve, double tenor) {
        return CdsLegs.protection(curve, tenor, RATE, RECOVERY) / CdsLegs.rpv01(curve, tenor, RATE);
    }

    private static String label(double tenor) {
        return String.format("%.0fY", tenor);
    }
}
