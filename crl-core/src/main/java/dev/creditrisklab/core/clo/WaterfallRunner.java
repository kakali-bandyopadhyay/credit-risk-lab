package dev.creditrisklab.core.clo;

import dev.creditrisklab.core.math.Bisection;
import dev.creditrisklab.core.math.Brent;
import dev.creditrisklab.core.math.FallbackRootFinder;
import dev.creditrisklab.core.math.NoBracketException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Template method for projecting collateral and applying quarterly waterfall step lists. */
public abstract class WaterfallRunner {
    private final CollateralEngine collateralEngine = new CollateralEngine();

    public final DealResult run(Deal deal, Scenario scenario) {
        List<WaterfallStep> interestSteps = List.copyOf(interestSteps(deal));
        List<WaterfallStep> principalSteps = List.copyOf(principalSteps(deal));
        Map<String, BigDecimal> loanBop = new LinkedHashMap<>();
        for (Loan loan : deal.pool()) loanBop.put(loan.id(), loan.par());
        Map<String, BigDecimal> noteBop = new LinkedHashMap<>();
        for (NoteClass note : deal.notes()) noteBop.put(note.name(), note.par());
        List<QuarterResult> quarters = new ArrayList<>();
        Map<String, Integer> firstBreach = new LinkedHashMap<>();

        for (int q = 1; q <= deal.maturityQuarters(); q++) {
            CollateralPeriod pool = collateralEngine.project(deal, scenario, q, loanBop);
            BigDecimal feeDue = Money.round(Money.rate(deal.seniorFeeRate())
                    .multiply(Money.QUARTER).multiply(pool.parBop()));
            Map<String, BigDecimal> intDue = new LinkedHashMap<>();
            for (NoteClass note : deal.notes()) {
                BigDecimal coupon = Money.rate(note.spread()).add(Money.rate(deal.rate3m()));
                intDue.put(note.name(), Money.round(noteBop.get(note.name())
                        .multiply(coupon).multiply(Money.QUARTER)));
            }
            Map<String, TestResult> tests = computeTests(deal, pool, feeDue, intDue, noteBop);
            for (TestResult result : tests.values()) {
                if (!result.passed()) firstBreach.putIfAbsent(result.cls(), q);
            }
            WaterfallState state = new WaterfallState(pool, feeDue, intDue, noteBop, tests);
            for (WaterfallStep step : interestSteps) step.apply(state);
            for (WaterfallStep step : principalSteps) step.apply(state);
            state.assertConserved(pool.interest(), pool.principalProceeds());
            quarters.add(new QuarterResult(q, pool, feeDue, state.feePaid(),
                    state.classFlows(), state.testOutcomes(), state.eqInterest(), state.eqPrincipal()));
            loanBop = new LinkedHashMap<>(pool.loanParEop());
            noteBop = new LinkedHashMap<>(state.outstanding());
        }
        return metrics(deal, quarters, firstBreach);
    }

    protected abstract List<WaterfallStep> interestSteps(Deal deal);
    protected abstract List<WaterfallStep> principalSteps(Deal deal);

    private static Map<String, TestResult> computeTests(Deal deal, CollateralPeriod pool,
            BigDecimal feeDue, Map<String, BigDecimal> intDue,
            Map<String, BigDecimal> noteBop) {
        Map<String, TestResult> results = new LinkedHashMap<>();
        BigDecimal icNumerator = Money.round(pool.interest().subtract(feeDue));
        for (int i = 0; i < deal.notes().size(); i++) {
            NoteClass note = deal.notes().get(i);
            if (!note.hasTests()) continue;
            BigDecimal ocDenominator = Money.ZERO;
            BigDecimal icDenominator = Money.ZERO;
            for (int j = 0; j <= i; j++) {
                NoteClass senior = deal.notes().get(j);
                ocDenominator = ocDenominator.add(noteBop.get(senior.name()));
                icDenominator = icDenominator.add(intDue.get(senior.name()));
            }
            double oc = ocDenominator.signum() == 0 ? Double.NaN
                    : pool.ocNumerator().doubleValue() / ocDenominator.doubleValue();
            double ic = icDenominator.signum() == 0 ? Double.NaN
                    : icNumerator.doubleValue() / icDenominator.doubleValue();
            boolean ocPass = Double.isNaN(oc) || oc >= note.ocTrigger();
            boolean icPass = Double.isNaN(ic) || ic >= note.icTrigger();
            results.put(note.name(), new TestResult(note.name(), oc, ic, ocPass, icPass));
        }
        return results;
    }

    private static DealResult metrics(Deal deal, List<QuarterResult> quarters,
                                      Map<String, Integer> firstBreach) {
        Map<String, Double> wal = new LinkedHashMap<>();
        Map<String, Double> loss = new LinkedHashMap<>();
        for (NoteClass note : deal.notes()) {
            double principal = 0.0;
            double weighted = 0.0;
            for (QuarterResult q : quarters) {
                ClassFlows flow = q.classes().get(note.name());
                double amount = flow.prinDiverted().add(flow.prinPaid()).doubleValue();
                principal += amount;
                weighted += (q.quarter() / 4.0) * amount;
            }
            wal.put(note.name(), principal == 0 ? 0.0 : weighted / principal);
            loss.put(note.name(), note.par().signum() == 0 ? 0.0
                    : (note.par().doubleValue() - principal) / note.par().doubleValue());
        }
        double eqPrincipal = 0.0;
        double eqWeighted = 0.0;
        double[] cashFlows = new double[quarters.size() + 1];
        cashFlows[0] = -deal.equityPar().doubleValue();
        for (QuarterResult q : quarters) {
            double principal = q.eqPrincipal().doubleValue();
            eqPrincipal += principal;
            eqWeighted += (q.quarter() / 4.0) * principal;
            cashFlows[q.quarter()] = q.eqInterest().add(q.eqPrincipal()).doubleValue();
        }
        wal.put("eq", eqPrincipal == 0 ? 0.0 : eqWeighted / eqPrincipal);
        loss.put("eq", deal.equityPar().signum() == 0 ? 0.0
                : (deal.equityPar().doubleValue() - eqPrincipal) / deal.equityPar().doubleValue());
        double irrQ;
        try {
            irrQ = new FallbackRootFinder(new Brent(), new Bisection())
                    .solve(rate -> npv(cashFlows, rate), -0.99, 1.0);
        } catch (NoBracketException e) {
            irrQ = Double.NaN;
        }
        double irrAnnual = Double.isNaN(irrQ) ? Double.NaN : Math.pow(1.0 + irrQ, 4) - 1.0;
        return new DealResult(quarters, wal, loss, irrQ, irrAnnual, firstBreach);
    }

    private static double npv(double[] cashFlows, double rate) {
        double discount = 1.0;
        double total = cashFlows[0];
        for (int t = 1; t < cashFlows.length; t++) {
            discount *= 1.0 + rate;
            total += cashFlows[t] / discount;
        }
        return total;
    }
}
