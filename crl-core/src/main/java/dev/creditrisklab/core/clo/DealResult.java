package dev.creditrisklab.core.clo;

import java.util.List;
import java.util.Map;

/** Deal results and lifetime metrics by tranche and equity. */
public record DealResult(List<QuarterResult> quarters, Map<String, Double> wal,
                         Map<String, Double> loss, double equityIrrQuarterly,
                         double equityIrrAnnual, Map<String, Integer> firstBreach) {
    public DealResult {
        quarters = List.copyOf(quarters);
        wal = Map.copyOf(wal);
        loss = Map.copyOf(loss);
        firstBreach = Map.copyOf(firstBreach);
    }
}
