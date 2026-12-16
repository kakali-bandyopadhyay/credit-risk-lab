package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.List;

/** Diverts interest to senior principal when a fixed quarter test fails. */
public record CoverageTestStep(String cls, List<String> paydownOrder,
                               double ocTrigger) implements WaterfallStep {
    public CoverageTestStep {
        if (cls == null || cls.isBlank()) throw new IllegalArgumentException("cls is required");
        paydownOrder = List.copyOf(paydownOrder);
        if (paydownOrder.isEmpty()) throw new IllegalArgumentException("paydownOrder is required");
        if (!Double.isFinite(ocTrigger) || ocTrigger <= 0) throw new IllegalArgumentException("ocTrigger must be positive");
    }

    @Override
    public void apply(WaterfallState state) {
        TestResult result = state.testResult(cls);
        if (result.passed()) {
            state.recordTest(new TestOutcome(result, null, false, Money.ZERO));
            return;
        }
        boolean divertAll = !result.icPass();
        BigDecimal cure = null;
        if (!divertAll) {
            BigDecimal denominator = state.outstandingTotal(paydownOrder);
            BigDecimal required = state.collateral().ocNumerator()
                    .divide(BigDecimal.valueOf(ocTrigger), MathContext.DECIMAL128);
            cure = Money.round(denominator.subtract(required).max(BigDecimal.ZERO));
        }
        BigDecimal target = divertAll ? state.interestAvailable() : cure;
        BigDecimal diverted = state.divertInterestToPrincipal(paydownOrder, target);
        state.recordTest(new TestOutcome(result, cure, divertAll, diverted));
    }
}
