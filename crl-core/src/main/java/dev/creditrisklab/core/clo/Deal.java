package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Immutable deal terms; list order defines pool aggregation and note priority. */
public record Deal(String name, double rate3m, double seniorFeeRate, double cccLimit,
                   double cccPrice, List<Loan> pool, List<NoteClass> notes,
                   BigDecimal equityPar) {
    public Deal {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        if (!Double.isFinite(rate3m) || rate3m < 0) throw new IllegalArgumentException("rate3m must be non-negative");
        if (!Double.isFinite(seniorFeeRate) || seniorFeeRate < 0) throw new IllegalArgumentException("seniorFeeRate must be non-negative");
        if (!Double.isFinite(cccLimit) || cccLimit < 0 || cccLimit > 1) throw new IllegalArgumentException("cccLimit must be between 0 and 1");
        if (!Double.isFinite(cccPrice) || cccPrice < 0 || cccPrice > 1) throw new IllegalArgumentException("cccPrice must be between 0 and 1");
        if (pool == null || pool.isEmpty()) throw new IllegalArgumentException("pool is required");
        if (notes == null || notes.isEmpty()) throw new IllegalArgumentException("notes are required");
        if (equityPar == null || equityPar.signum() < 0) throw new IllegalArgumentException("equityPar must be non-negative");
        pool = List.copyOf(pool);
        notes = List.copyOf(notes);
        equityPar = Money.round(equityPar);
        Set<String> loanIds = new HashSet<>();
        for (Loan loan : pool) {
            if (!loanIds.add(loan.id())) throw new IllegalArgumentException("duplicate loan id: " + loan.id());
        }
        Set<String> noteNames = new HashSet<>();
        for (NoteClass note : notes) {
            if (!noteNames.add(note.name())) throw new IllegalArgumentException("duplicate class name: " + note.name());
        }
    }

    public int maturityQuarters() {
        return pool.stream().mapToInt(Loan::maturityQuarter).max().orElse(0);
    }
}
