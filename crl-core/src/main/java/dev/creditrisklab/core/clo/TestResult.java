package dev.creditrisklab.core.clo;

/** Coverage-test ratios and pass/fail fixed at the start of the quarter's waterfall. */
public record TestResult(String cls, double oc, double ic, boolean ocPass, boolean icPass) {
    public boolean passed() { return ocPass && icPass; }
}
