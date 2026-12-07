package dev.creditrisklab.core.cds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Risk-measure tests: the C4 CS01 fixture, plus the spec's properties for at-par CS01,
 * sign by side, bucketed-vs-parallel additivity and jump-to-default.
 */
class CdsPricerTest {

    private static final K1Fixture FIXTURE = K1Fixture.get();
    private static final CdsPricer PRICER = new CdsPricer();
    private static final double NOTIONAL = 10_000_000.0;
    private static final double COUPON_100_BP = 0.01;

    /** C2 curve quotes: 50 / 70 / 90 / 100 / 110 bp. */
    private static final List<CdsQuote> NORMAL = quotes(50, 70, 90, 100, 110);

    private static final CdsPosition BUYER_5Y =
            new CdsPosition(CdsSide.BUYER, NOTIONAL, COUPON_100_BP, 5.0);
    private static final CdsPosition SELLER_5Y =
            new CdsPosition(CdsSide.SELLER, NOTIONAL, COUPON_100_BP, 5.0);

    @Test
    void mtmCs01AndAnnuityMatchTheCs01Fixture() {
        HazardCurve base = PRICER.curve(NORMAL);
        double mtm = PRICER.mtm(base, BUYER_5Y);
        assertRelative(FIXTURE.value("C4", "v", 5.0), mtm,
                FIXTURE.tolerance("C4", "v", 5.0), "C4 V");

        double mtmBumped = PRICER.mtm(PRICER.curve(widened(NORMAL, CdsPricer.ONE_BASIS_POINT)),
                BUYER_5Y);
        assertRelative(FIXTURE.value("C4", "v_1bp", 5.0), mtmBumped,
                FIXTURE.tolerance("C4", "v_1bp", 5.0), "C4 V(+1bp)");

        double cs01 = PRICER.cs01Parallel(NORMAL, BUYER_5Y);
        assertRelative(FIXTURE.value("C4", "cs01", 5.0), cs01,
                FIXTURE.tolerance("C4", "cs01", 5.0), "C4 CS01");
        assertEquals(cs01, mtmBumped - mtm, 1e-9, "CS01 is V(+1bp) - V");

        double annuity = NOTIONAL * PRICER.rpv01(base, 5.0) * CdsPricer.ONE_BASIS_POINT;
        assertRelative(FIXTURE.value("C4", "npv01", 5.0), annuity,
                FIXTURE.tolerance("C4", "npv01", 5.0), "C4 N * RPV01(5Y) * 1bp");
        assertRelative(annuity, cs01, 0.02, "CS01 within 2% of N * RPV01 * 1bp");
    }

    @Test
    void atParCs01IsCloseToNotionalTimesRpv01() {
        HazardCurve base = PRICER.curve(NORMAL);
        CdsPosition atPar = new CdsPosition(CdsSide.BUYER, NOTIONAL,
                PRICER.parSpread(base, 5.0), 5.0);

        assertEquals(0.0, PRICER.mtm(base, atPar), 1e-9, "at-par MTM is zero");
        double annuity = NOTIONAL * PRICER.rpv01(base, 5.0) * CdsPricer.ONE_BASIS_POINT;
        assertRelative(annuity, PRICER.cs01Parallel(NORMAL, atPar), 0.02,
                "at-par CS01 within 2% of N * RPV01 * 1bp");
    }

    @Test
    void mtmAndCs01ChangeSignWithSide() {
        HazardCurve base = PRICER.curve(NORMAL);
        assertEquals(-PRICER.mtm(base, BUYER_5Y), PRICER.mtm(base, SELLER_5Y), 1e-6,
                "buyer and seller MTM are exact negatives");

        double buyerCs01 = PRICER.cs01Parallel(NORMAL, BUYER_5Y);
        assertTrue(buyerCs01 > 0.0, "a protection buyer gains when spreads widen");
        assertEquals(-buyerCs01, PRICER.cs01Parallel(NORMAL, SELLER_5Y), 1e-6,
                "seller CS01 is the buyer's negative");
    }

    @Test
    void bucketedCs01SumsToTheParallelBump() {
        Map<Double, Double> bucketed = PRICER.cs01Bucketed(NORMAL, BUYER_5Y);
        double sum = bucketed.values().stream().mapToDouble(Double::doubleValue).sum();
        double parallel = PRICER.cs01Parallel(NORMAL, BUYER_5Y);

        assertEquals(5, bucketed.size(), "one bucket per quote");
        assertRelative(parallel, sum, 0.05, "bucketed CS01s sum to parallel within 5%");
        assertTrue(bucketed.get(5.0) > 0.0, "5Y bucket drives the position");
        assertEquals(0.0, bucketed.get(7.0), 1e-9,
                "7Y and 10Y bumps cannot move a 5Y position");
        assertEquals(0.0, bucketed.get(10.0), 1e-9);
    }

    @Test
    void jtdIsNotionalTimesLgdLessMtm() {
        HazardCurve base = PRICER.curve(NORMAL);
        double mtm = PRICER.mtm(base, BUYER_5Y);
        double buyerJtd = PRICER.jtd(base, BUYER_5Y);

        assertEquals(NOTIONAL * (1.0 - PRICER.recovery()) - mtm, buyerJtd, 1e-6,
                "buyer JTD = N * (1 - R) - V");
        assertEquals(-buyerJtd, PRICER.jtd(base, SELLER_5Y), 1e-6,
                "seller JTD is the buyer's negative");
        assertTrue(buyerJtd > 0.0, "a buyer is owed the loss given default");
    }

    @Test
    void rejectsPositionBeyondTheLastTenor() {
        HazardCurve curve = PRICER.curve(quotes(50, 70, 90)); // 1Y, 3Y, 5Y
        CdsPosition beyond = new CdsPosition(CdsSide.BUYER, NOTIONAL, COUPON_100_BP, 7.25);

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> PRICER.mtm(curve, beyond));
        assertTrue(thrown.getMessage().contains("7.25"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("5.0"), thrown.getMessage());
        assertThrows(IllegalArgumentException.class, () -> PRICER.jtd(curve, beyond));
    }

    private static List<CdsQuote> quotes(double... spreadsBp) {
        double[] tenors = {1.0, 3.0, 5.0, 7.0, 10.0};
        List<CdsQuote> quotes = new ArrayList<>();
        for (int i = 0; i < spreadsBp.length; i++) {
            quotes.add(new CdsQuote(tenors[i], spreadsBp[i] / 1e4));
        }
        return quotes;
    }

    private static List<CdsQuote> widened(List<CdsQuote> quotes, double shift) {
        List<CdsQuote> bumped = new ArrayList<>();
        for (CdsQuote quote : quotes) {
            bumped.add(new CdsQuote(quote.tenorYears(), quote.spreadDecimal() + shift));
        }
        return bumped;
    }

    private static void assertRelative(double expected, double actual, double tolerance,
                                       String message) {
        assertEquals(0.0, Math.abs(actual - expected) / Math.abs(expected), tolerance, message);
    }
}
