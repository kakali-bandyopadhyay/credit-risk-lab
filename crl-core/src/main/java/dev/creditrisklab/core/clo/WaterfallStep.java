package dev.creditrisklab.core.clo;

/** One cash-allocation operation in the ordered waterfall. */
@FunctionalInterface
public interface WaterfallStep {
    void apply(WaterfallState state);
}

record PayFee() implements WaterfallStep {
    @Override public void apply(WaterfallState state) { state.payFee(); }
}

record PayInterest(String cls) implements WaterfallStep {
    @Override public void apply(WaterfallState state) { state.payInterest(cls); }
}

record PayPrincipalSequential(java.util.List<String> order) implements WaterfallStep {
    @Override public void apply(WaterfallState state) { state.payPrincipal(order); }
}

record ResidualInterestToEquity() implements WaterfallStep {
    @Override public void apply(WaterfallState state) { state.residualInterestToEquity(); }
}

record ResidualPrincipalToEquity() implements WaterfallStep {
    @Override public void apply(WaterfallState state) { state.residualPrincipalToEquity(); }
}
