package dev.creditrisklab.core.clo;

import java.math.BigDecimal;

/** A debt tranche, ordered senior to junior in {@link Deal#notes()}. */
public record NoteClass(String name, BigDecimal par, double spread,
                        Double ocTrigger, Double icTrigger) {
    public NoteClass {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        if (par == null || par.signum() < 0) throw new IllegalArgumentException("par must be non-negative");
        if (!Double.isFinite(spread) || spread < 0) throw new IllegalArgumentException("spread must be non-negative");
        if ((ocTrigger == null) != (icTrigger == null)) {
            throw new IllegalArgumentException("OC and IC triggers must both be present or absent");
        }
        if (ocTrigger != null && (!Double.isFinite(ocTrigger) || ocTrigger <= 0
                || !Double.isFinite(icTrigger) || icTrigger <= 0)) {
            throw new IllegalArgumentException("coverage triggers must be positive and finite");
        }
        par = Money.round(par);
    }

    public boolean hasTests() {
        return ocTrigger != null;
    }
}
