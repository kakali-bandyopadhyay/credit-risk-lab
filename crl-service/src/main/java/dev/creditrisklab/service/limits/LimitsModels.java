package dev.creditrisklab.service.limits;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Fixed response shapes used by the limits, contributions, and book summary routes. */
public final class LimitsModels {
    private LimitsModels() {}

    public record ValueWithUnit(double value, String unit) {}

    public record LimitsResponse(
            LocalDate asOf,
            String book,
            String limitsVersion,
            Map<String, ValueWithUnit> limits) {}

    public record LimitCheckResponse(
            LocalDate asOf,
            String book,
            String limitsVersion,
            String varRunId,
            List<Map<String, Object>> checks,
            List<Map<String, Object>> breaches) {}

    public record BookSummaryResponse(
            LocalDate asOf,
            String book,
            ValueWithUnit positions,
            ValueWithUnit net_cs01,
            ValueWithUnit ig_cs01,
            ValueWithUnit hy_cs01,
            ValueWithUnit gross_notional) {}
}
