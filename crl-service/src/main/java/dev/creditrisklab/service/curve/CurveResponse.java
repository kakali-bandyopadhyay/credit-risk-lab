package dev.creditrisklab.service.curve;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record CurveResponse(String curveId, String modelVersion, LocalDate asOf,
                            UnitValues tenors, UnitValues spreadsBp,
                            UnitValues hazardRates, UnitValues survival,
                            Instant createdAt) {
    public record UnitValues(String unit, List<Double> values) {}
}
