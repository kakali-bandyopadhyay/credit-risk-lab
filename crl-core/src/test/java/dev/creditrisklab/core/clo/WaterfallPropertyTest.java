package dev.creditrisklab.core.clo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WaterfallPropertyTest {
    private final Deal deal = toyDeal();
    private final StandardWaterfallRunner runner = new StandardWaterfallRunner();

    @Test
    void conservesCashForToyAndScenarioRuns() {
        for (Scenario scenario : List.of(
                new Scenario("T1", new ScheduledDefaults(Map.of("L4", 2)), 0, 0.50),
                new Scenario("T2", new ScheduledDefaults(Map.of("L2", 2)), 0, 0.50),
                new Scenario("T3", new CdrDefaults(0.06), 0.10, 0.50),
                new Scenario("base", new CdrDefaults(0.02), 0.15, 0.65),
                new Scenario("stress", new CdrDefaults(0.06), 0.10, 0.50),
                new Scenario("severe", new CdrDefaults(0.10), 0.05, 0.40))) {
            DealResult result = runner.run(deal, scenario);
            assertEquals(4, result.quarters().size());
            for (QuarterResult quarter : result.quarters()) {
                BigDecimal uses = quarter.feePaid().add(quarter.eqInterest()).add(quarter.eqPrincipal());
                for (ClassFlows flow : quarter.classes().values()) {
                    uses = uses.add(flow.intPaid()).add(flow.prinDiverted()).add(flow.prinPaid());
                }
                assertEquals(quarter.pool().interest().add(quarter.pool().principalProceeds()), uses,
                        "cash conservation in " + scenario.name() + " Q" + quarter.quarter());
            }
        }
    }

    @Test
    void strictPriorityIsMaintained() {
        for (Scenario scenario : List.of(
                new Scenario("T1", new ScheduledDefaults(Map.of("L4", 2)), 0, 0.50),
                new Scenario("T2", new ScheduledDefaults(Map.of("L2", 2)), 0, 0.50),
                new Scenario("T3", new CdrDefaults(0.06), 0.10, 0.50))) {
            for (QuarterResult quarter : runner.run(deal, scenario).quarters()) {
                boolean shortfallSeen = false;
                for (NoteClass note : deal.notes()) {
                    ClassFlows flow = quarter.classes().get(note.name());
                    if (shortfallSeen) assertEquals(Money.ZERO, flow.intPaid());
                    if (flow.intShort().signum() > 0) shortfallSeen = true;
                }
                if (shortfallSeen) assertEquals(Money.ZERO, quarter.eqInterest());
                boolean seniorOutstanding = false;
                for (NoteClass note : deal.notes()) {
                    ClassFlows flow = quarter.classes().get(note.name());
                    if (seniorOutstanding) assertEquals(Money.ZERO, flow.prinPaid());
                    if (flow.eop().signum() > 0) seniorOutstanding = true;
                }
            }
        }
    }

    @Test
    void t1BTestDivertsExactOcCureAndIncludesRecoveryCash() {
        QuarterResult q2 = runner.run(deal,
                new Scenario("T1", new ScheduledDefaults(Map.of("L4", 2)), 0, 0.50))
                .quarters().get(1);
        assertEquals(new BigDecimal("408163.27"), q2.tests().get("B").cure());
        assertEquals(q2.tests().get("B").cure(), q2.tests().get("B").diverted());
        assertEquals(new BigDecimal("97500000.00"), q2.pool().ocNumerator());
        assertEquals(new BigDecimal("2500000.00"), q2.pool().recoveries());
        assertEquals(new BigDecimal("95000000.00"), q2.pool().parEop());
        assertEquals(q2.pool().parEop(), q2.pool().ocNumerator()
                .subtract(q2.pool().principalProceeds()));
        double curedOc = q2.pool().ocNumerator().doubleValue()
                / (80_000_000.00 - q2.tests().get("B").diverted().doubleValue());
        assertTrue(curedOc >= 1.225 && curedOc <= 1.225 + 1e-9);
    }

    @Test
    void aFailDivertsAvailableInterestBeforeJuniors() {
        QuarterResult q2 = runner.run(deal,
                new Scenario("T2", new ScheduledDefaults(Map.of("L2", 2)), 0, 0.50))
                .quarters().get(1);
        assertEquals(Money.ZERO, q2.classes().get("B").intPaid());
        assertEquals(Money.ZERO, q2.classes().get("C").intPaid());
        assertEquals(Money.ZERO, q2.eqInterest());
        assertEquals(new BigDecimal("312500.00"), q2.tests().get("A").diverted());
        assertEquals(q2.pool().interest().subtract(q2.feePaid())
                .subtract(q2.classes().get("A").intPaid()), q2.tests().get("A").diverted());
    }

    @Test
    void t2Q3UsesHalfEvenForTheExactHalfCent() {
        QuarterResult q3 = runner.run(deal,
                new Scenario("T2", new ScheduledDefaults(Map.of("L2", 2)), 0, 0.50))
                .quarters().get(2);
        assertEquals(new BigDecimal("751953.12"), q3.classes().get("A").intDue());
    }

    @Test
    void diversionNeverExceedsCureOrOutstandingPrincipal() {
        for (Scenario scenario : List.of(
                new Scenario("T1", new ScheduledDefaults(Map.of("L4", 2)), 0, 0.50),
                new Scenario("T2", new ScheduledDefaults(Map.of("L2", 2)), 0, 0.50),
                new Scenario("T3", new CdrDefaults(0.06), 0.10, 0.50))) {
            for (QuarterResult quarter : runner.run(deal, scenario).quarters()) {
                for (TestOutcome outcome : quarter.tests().values()) {
                    if (outcome.cure() != null) assertTrue(outcome.diverted().compareTo(outcome.cure()) <= 0);
                }
                for (ClassFlows flow : quarter.classes().values()) {
                    assertTrue(flow.prinDiverted().compareTo(flow.bop()) <= 0);
                    assertTrue(flow.eop().signum() >= 0);
                }
            }
        }
    }

    @Test
    void capsCureAtRemainingSeniorParAndLeavesCashForBInterest() {
        CollateralPeriod pool = new CollateralPeriod(1, new BigDecimal("110.00"), Money.ZERO,
                new BigDecimal("100.00"), Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO,
                new BigDecimal("110.00"), Money.ZERO, Money.ZERO, new BigDecimal("-100.00"), Map.of());
        WaterfallState state = new WaterfallState(pool, Money.ZERO,
                Map.of("A", Money.ZERO, "B", new BigDecimal("10.00")),
                Map.of("A", new BigDecimal("10.00"), "B", new BigDecimal("10.00")),
                Map.of("A", new TestResult("A", 0.0, Double.NaN, false, true)));
        new PayFee().apply(state);
        new PayInterest("A").apply(state);
        new CoverageTestStep("A", List.of("A"), 1.30).apply(state);
        new PayInterest("B").apply(state);
        new ResidualInterestToEquity().apply(state);
        new PayPrincipalSequential(List.of("A", "B")).apply(state);
        new ResidualPrincipalToEquity().apply(state);
        state.assertConserved(pool.interest(), pool.principalProceeds());
        assertEquals(Money.ZERO, state.classFlows().get("A").eop());
        assertTrue(state.classFlows().get("B").intPaid().signum() > 0);
    }

    static Deal toyDeal() {
        return new Deal("TOY-K2", 0.04, 0.0015, 0.075, 0.70,
                List.of(new Loan("L1", new BigDecimal("40000000.00"), "BB", 0.03, 4),
                        new Loan("L2", new BigDecimal("30000000.00"), "B", 0.0375, 4),
                        new Loan("L3", new BigDecimal("20000000.00"), "B", 0.0375, 4),
                        new Loan("L4", new BigDecimal("5000000.00"), "CCC", 0.05, 4),
                        new Loan("L5", new BigDecimal("5000000.00"), "CCC", 0.05, 4)),
                List.of(new NoteClass("A", new BigDecimal("70000000.00"), 0.015, 1.30, 1.20),
                        new NoteClass("B", new BigDecimal("10000000.00"), 0.025, 1.225, 1.10),
                        new NoteClass("C", new BigDecimal("5000000.00"), 0.04, null, null)),
                new BigDecimal("15000000.00"));
    }
}
