package dev.creditrisklab.core.clo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class K2OracleTest {
    private static final K2Fixture FIXTURE = K2Fixture.get();
    private static final Deal DEAL = WaterfallPropertyTest.toyDeal();

    static Stream<Arguments> cases() {
        return Stream.of(
                Arguments.of("T1", new Scenario("T1", new ScheduledDefaults(Map.of("L4", 2)), 0, 0.50)),
                Arguments.of("T2", new Scenario("T2", new ScheduledDefaults(Map.of("L2", 2)), 0, 0.50)),
                Arguments.of("T3", new Scenario("T3", new CdrDefaults(0.06), 0.10, 0.50)));
    }

    @ParameterizedTest(name = "Excel oracle {0}")
    @MethodSource("cases")
    void matchesEveryFixtureRow(String caseName, Scenario scenario) {
        DealResult result = new StandardWaterfallRunner().run(DEAL, scenario);
        for (K2Fixture.Row row : FIXTURE.rows(caseName)) {
            Object actual = lookup(result, row.quarter(), row.item());
            assertExpected(row, actual);
        }
    }

    private static void assertExpected(K2Fixture.Row row, Object actual) {
        String expected = row.expected();
        String label = row.caseName() + " Q" + row.quarter() + " " + row.item();
        if (actual instanceof BigDecimal money) {
            assertEquals(0, money.compareTo(new BigDecimal(expected)), label);
        } else if (actual instanceof Boolean value) {
            assertEquals(Boolean.parseBoolean(expected), value, label);
        } else if (actual instanceof String text) {
            assertEquals(expected, text, label);
        } else if (actual instanceof Number number) {
            assertTrue(Math.abs(number.doubleValue() - Double.parseDouble(expected))
                    <= Double.parseDouble(row.tolerance()),
                    () -> label + " expected " + expected + " but was " + number);
        } else {
            throw new AssertionError("unsupported fixture value for " + label + ": " + actual);
        }
    }

    private static Object lookup(DealResult result, int quarter, String item) {
        if (quarter == 0) return metric(result, item);
        QuarterResult q = result.quarters().get(quarter - 1);
        if (item.startsWith("pool.")) {
            return switch (item.substring(5)) {
                case "par_bop" -> q.pool().parBop();
                case "defaults" -> q.pool().defaults();
                case "interest" -> q.pool().interest();
                case "scheduled" -> q.pool().scheduled();
                case "prepay" -> q.pool().prepay();
                case "recoveries" -> q.pool().recoveries();
                case "pp" -> q.pool().principalProceeds();
                case "par_eop" -> q.pool().parEop();
                case "ccc_par_eop" -> q.pool().cccParEop();
                case "ccc_haircut" -> q.pool().cccHaircut();
                case "oc_numerator" -> q.pool().ocNumerator();
                default -> throw new AssertionError("unknown fixture item: " + item);
            };
        }
        if (item.equals("fee.due")) return q.feeDue();
        if (item.equals("fee.paid")) return q.feePaid();
        if (item.equals("eq.int")) return q.eqInterest();
        if (item.equals("eq.prin")) return q.eqPrincipal();
        for (String cls : new String[]{"A", "B", "C"}) {
            if (item.startsWith(cls + ".")) return classValue(q, cls, item.substring(2));
        }
        throw new AssertionError("unknown fixture item: " + item);
    }

    private static Object classValue(QuarterResult q, String cls, String field) {
        ClassFlows flow = q.classes().get(cls);
        TestOutcome outcome = q.tests().get(cls);
        return switch (field) {
            case "bop" -> flow.bop();
            case "int_due" -> flow.intDue();
            case "int_paid" -> flow.intPaid();
            case "int_short" -> flow.intShort();
            case "prin_diverted" -> flow.prinDiverted();
            case "prin_paid" -> flow.prinPaid();
            case "eop" -> flow.eop();
            case "oc" -> requireTest(outcome, cls).oc();
            case "ic" -> requireTest(outcome, cls).ic();
            case "oc_pass" -> requireTest(outcome, cls).ocPass();
            case "ic_pass" -> requireTest(outcome, cls).icPass();
            case "cure" -> {
                TestOutcome test = requireOutcome(outcome, cls);
                yield test.divertAll() ? "ALL" : test.cure();
            }
            case "diverted" -> requireOutcome(outcome, cls).diverted();
            default -> throw new AssertionError("unknown fixture item: " + cls + "." + field);
        };
    }

    private static Object metric(DealResult result, String item) {
        if (item.endsWith(".wal")) return result.wal().get(item.substring(0, item.length() - 4));
        if (item.endsWith(".loss")) return result.loss().get(item.substring(0, item.length() - 5));
        return switch (item) {
            case "eq.irr_q" -> result.equityIrrQuarterly();
            case "eq.irr_annual" -> result.equityIrrAnnual();
            case "A.first_breach", "B.first_breach", "C.first_breach" ->
                    result.firstBreach().containsKey(item.substring(0, 1))
                            ? result.firstBreach().get(item.substring(0, 1)).toString() : "NONE";
            default -> throw new AssertionError("unknown fixture metric: " + item);
        };
    }

    private static TestResult requireTest(TestOutcome outcome, String cls) {
        if (outcome == null) throw new AssertionError("missing test result for " + cls);
        return outcome.result();
    }

    private static TestOutcome requireOutcome(TestOutcome outcome, String cls) {
        if (outcome == null) throw new AssertionError("missing test outcome for " + cls);
        return outcome;
    }
}
