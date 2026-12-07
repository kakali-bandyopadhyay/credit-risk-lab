package dev.creditrisklab.service.curve;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record CurveResponse(String curveId, String modelVersion, LocalDate asOf,
                            List<Double> tenors, List<Double> spreadsBp,
                            List<Double> hazardRates, List<Double> survival,
                            Instant createdAt) {}
