package dev.creditrisklab.service.risk;

import java.util.List;

public record CdsRiskResponse(List<PositionRisk> positions) {
    public record PositionRisk(String positionId, double mtm, double rpv01, double parSpread,
                               double cs01Parallel,
                               java.util.Map<Double, Double> cs01Bucketed, double jtd) {}
}
