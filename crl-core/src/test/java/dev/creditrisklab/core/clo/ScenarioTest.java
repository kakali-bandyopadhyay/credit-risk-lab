package dev.creditrisklab.core.clo;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class ScenarioTest {
    @Test
    void generatedPoolHasMonotoneStressMetrics() {
        Deal deal = generatedDeal();
        StandardWaterfallRunner runner = new StandardWaterfallRunner();
        DealResult base = runner.run(deal, new Scenario("base", new CdrDefaults(0.02), 0.15, 0.65));
        DealResult stress = runner.run(deal, new Scenario("stress", new CdrDefaults(0.06), 0.10, 0.50));
        DealResult severe = runner.run(deal, new Scenario("severe", new CdrDefaults(0.10), 0.05, 0.40));

        assertConserved(base);
        assertConserved(stress);
        assertConserved(severe);
        assertTrue(base.equityIrrQuarterly() > stress.equityIrrQuarterly());
        assertTrue(stress.equityIrrQuarterly() > severe.equityIrrQuarterly());
        assertTrue(severe.loss().get("A") <= severe.loss().get("B"));
        assertTrue(severe.loss().get("B") <= severe.loss().get("C"));
        assertTrue(severe.loss().get("C") <= severe.loss().get("eq"));
        for (String cls : severe.firstBreach().keySet()) {
            assertTrue(stress.firstBreach().getOrDefault(cls, Integer.MAX_VALUE)
                    >= severe.firstBreach().get(cls));
        }
    }

    private static void assertConserved(DealResult result) {
        for (QuarterResult quarter : result.quarters()) {
            BigDecimal uses = quarter.feePaid().add(quarter.eqInterest()).add(quarter.eqPrincipal());
            for (ClassFlows flow : quarter.classes().values()) {
                uses = uses.add(flow.intPaid()).add(flow.prinDiverted()).add(flow.prinPaid());
            }
            assertTrue(quarter.pool().interest().add(quarter.pool().principalProceeds())
                    .compareTo(uses) == 0, "cash conservation in Q" + quarter.quarter());
        }
    }

    private static Deal generatedDeal() {
        SplittableRandom random = new SplittableRandom(42);
        List<Loan> pool = new ArrayList<>();
        BigDecimal total = Money.ZERO;
        for (int i = 1; i <= 40; i++) {
            BigDecimal par = BigDecimal.valueOf(random.nextLong(100_000_000L, 400_000_001L), 2);
            double spread = random.nextDouble(0.025, 0.060000001);
            int maturity = random.nextInt(4, 25);
            String rating = i % 8 == 0 ? "CCC" : "B";
            pool.add(new Loan("G" + i, par, rating, spread, maturity));
            total = total.add(par);
        }
        BigDecimal a = Money.round(total.multiply(new BigDecimal("0.62")));
        BigDecimal b = Money.round(total.multiply(new BigDecimal("0.10")));
        BigDecimal c = Money.round(total.multiply(new BigDecimal("0.06")));
        BigDecimal eq = Money.round(total.subtract(a).subtract(b).subtract(c));
        return new Deal("GENERATED", 0.04, 0.0015, 0.075, 0.70, pool,
                List.of(new NoteClass("A", a, 0.015, 1.30, 1.20),
                        new NoteClass("B", b, 0.025, 1.225, 1.10),
                        new NoteClass("C", c, 0.04, null, null)), eq);
    }
}
