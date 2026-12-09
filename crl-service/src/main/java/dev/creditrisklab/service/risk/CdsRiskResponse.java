package dev.creditrisklab.service.risk;

import java.util.List;

public record CdsRiskResponse(List<PositionRisk> positions) {
    public record UnitValue(double value, String unit) {}
    public record UnitMap(String unit, java.util.Map<Double, Double> values) {}
    public record PositionRisk(String positionId, UnitValue mtm, UnitValue rpv01, UnitValue parSpread,
                               UnitValue cs01Parallel, UnitMap cs01Bucketed, UnitValue jtd) {}
}
