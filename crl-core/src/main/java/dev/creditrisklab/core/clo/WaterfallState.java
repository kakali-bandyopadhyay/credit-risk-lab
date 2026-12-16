package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Mutable cash and balance state for one quarter of a waterfall run. */
public final class WaterfallState {
    private final CollateralPeriod collateral;
    private final BigDecimal initialInterest;
    private final BigDecimal initialPrincipal;
    private final BigDecimal feeDue;
    private final Map<String, BigDecimal> intDue;
    private final Map<String, BigDecimal> bop;
    private final Map<String, BigDecimal> outstanding;
    private final Map<String, BigDecimal> intPaid = new LinkedHashMap<>();
    private final Map<String, BigDecimal> prinDiverted = new LinkedHashMap<>();
    private final Map<String, BigDecimal> prinPaid = new LinkedHashMap<>();
    private final Map<String, TestResult> testResults;
    private final Map<String, TestOutcome> testOutcomes = new LinkedHashMap<>();
    private BigDecimal interestAvailable;
    private BigDecimal principalAvailable;
    private BigDecimal feePaid = Money.ZERO;
    private BigDecimal eqInterest = Money.ZERO;
    private BigDecimal eqPrincipal = Money.ZERO;

    public WaterfallState(CollateralPeriod collateral, BigDecimal feeDue,
                         Map<String, BigDecimal> intDue,
                         Map<String, BigDecimal> noteBop,
                         Map<String, TestResult> testResults) {
        this.collateral = collateral;
        this.initialInterest = collateral.interest();
        this.initialPrincipal = collateral.principalProceeds();
        this.interestAvailable = collateral.interest();
        this.principalAvailable = collateral.principalProceeds();
        this.feeDue = feeDue;
        this.intDue = new LinkedHashMap<>(intDue);
        this.bop = new LinkedHashMap<>(noteBop);
        this.outstanding = new LinkedHashMap<>(noteBop);
        this.testResults = new LinkedHashMap<>(testResults);
        for (String cls : noteBop.keySet()) {
            intPaid.put(cls, Money.ZERO);
            prinDiverted.put(cls, Money.ZERO);
            prinPaid.put(cls, Money.ZERO);
        }
    }

    public CollateralPeriod collateral() { return collateral; }
    public BigDecimal interestAvailable() { return interestAvailable; }
    public BigDecimal principalAvailable() { return principalAvailable; }
    public BigDecimal feeDue() { return feeDue; }
    public BigDecimal feePaid() { return feePaid; }
    public BigDecimal eqInterest() { return eqInterest; }
    public BigDecimal eqPrincipal() { return eqPrincipal; }
    public Map<String, BigDecimal> intDue() { return Map.copyOf(intDue); }
    public Map<String, BigDecimal> intPaid() { return Map.copyOf(intPaid); }
    public Map<String, BigDecimal> bop() { return Map.copyOf(bop); }
    public Map<String, BigDecimal> outstanding() { return Map.copyOf(outstanding); }
    public Map<String, BigDecimal> prinDiverted() { return Map.copyOf(prinDiverted); }
    public Map<String, BigDecimal> prinPaid() { return Map.copyOf(prinPaid); }
    public Map<String, TestOutcome> testOutcomes() { return Map.copyOf(testOutcomes); }

    TestResult testResult(String cls) {
        TestResult result = testResults.get(cls);
        if (result == null) throw new IllegalArgumentException("no test result for class " + cls);
        return result;
    }

    void recordTest(TestOutcome outcome) { testOutcomes.put(outcome.result().cls(), outcome); }

    void payFee() {
        feePaid = min(interestAvailable, feeDue);
        interestAvailable = interestAvailable.subtract(feePaid);
    }

    void payInterest(String cls) {
        BigDecimal due = require(intDue, cls, "interest due");
        BigDecimal paid = min(interestAvailable, due);
        intPaid.put(cls, paid);
        interestAvailable = interestAvailable.subtract(paid);
    }

    BigDecimal outstandingTotal(List<String> order) {
        BigDecimal total = Money.ZERO;
        for (String cls : order) total = total.add(require(outstanding, cls, "outstanding"));
        return Money.round(total);
    }

    BigDecimal divertInterestToPrincipal(List<String> order, BigDecimal requested) {
        BigDecimal target = min(interestAvailable, Money.round(requested));
        target = min(target, outstandingTotal(order));
        BigDecimal remaining = target;
        for (String cls : order) {
            if (remaining.signum() == 0) break;
            BigDecimal balance = require(outstanding, cls, "outstanding");
            BigDecimal paid = min(remaining, balance);
            outstanding.put(cls, balance.subtract(paid));
            prinDiverted.put(cls, prinDiverted.get(cls).add(paid));
            remaining = remaining.subtract(paid);
        }
        BigDecimal diverted = target.subtract(remaining);
        interestAvailable = interestAvailable.subtract(diverted);
        return Money.round(diverted);
    }

    void payPrincipal(List<String> order) {
        for (String cls : order) {
            if (principalAvailable.signum() == 0) break;
            BigDecimal balance = require(outstanding, cls, "outstanding");
            BigDecimal paid = min(principalAvailable, balance);
            outstanding.put(cls, balance.subtract(paid));
            prinPaid.put(cls, prinPaid.get(cls).add(paid));
            principalAvailable = principalAvailable.subtract(paid);
        }
    }

    void residualInterestToEquity() {
        eqInterest = interestAvailable;
        interestAvailable = Money.ZERO;
    }

    void residualPrincipalToEquity() {
        eqPrincipal = principalAvailable;
        principalAvailable = Money.ZERO;
    }

    public Map<String, ClassFlows> classFlows() {
        Map<String, ClassFlows> flows = new LinkedHashMap<>();
        for (String cls : bop.keySet()) {
            BigDecimal due = intDue.get(cls);
            BigDecimal paid = intPaid.get(cls);
            flows.put(cls, new ClassFlows(bop.get(cls), due, paid,
                    Money.round(due.subtract(paid)), prinDiverted.get(cls),
                    prinPaid.get(cls), outstanding.get(cls)));
        }
        return Map.copyOf(flows);
    }

    public void assertConserved(BigDecimal interest, BigDecimal pp) {
        BigDecimal used = feePaid.add(eqInterest).add(eqPrincipal);
        for (String cls : bop.keySet()) {
            used = used.add(intPaid.get(cls)).add(prinDiverted.get(cls)).add(prinPaid.get(cls));
        }
        BigDecimal sources = Money.round(interest.add(pp));
        if (used.compareTo(sources) != 0) {
            throw new IllegalStateException("cash not conserved: sources=" + sources + ", uses=" + used);
        }
        if (interest.compareTo(initialInterest) != 0 || pp.compareTo(initialPrincipal) != 0) {
            throw new IllegalArgumentException("conservation check inputs differ from the quarter sources");
        }
    }

    private static BigDecimal require(Map<String, BigDecimal> map, String cls, String field) {
        BigDecimal value = map.get(cls);
        if (value == null) throw new IllegalArgumentException("unknown class " + cls + " for " + field);
        return value;
    }

    private static BigDecimal min(BigDecimal a, BigDecimal b) { return a.min(b); }
}
