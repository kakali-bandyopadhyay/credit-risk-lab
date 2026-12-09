package dev.creditrisklab.service.runs;

import dev.creditrisklab.service.config.BookCurrency;
import java.util.Map;

/** Closed mapping from every run measure to its unit code. */
public final class MeasureUnits {
    private enum Unit { CURRENCY, CURRENCY_PER_BP, BP, DECIMAL_RATE, ANNUITY_FACTOR, PER_YEAR, PROBABILITY, STATISTIC, COUNT, CODE, YEARS }

    private static final Map<String, Unit> REGISTRY = Map.ofEntries(
            Map.entry("VAR_99", Unit.CURRENCY), Map.entry("VAR_99_SENS", Unit.CURRENCY),
            Map.entry("ES_975", Unit.CURRENCY), Map.entry("ES_975_SENS", Unit.CURRENCY),
            Map.entry("ES_99", Unit.CURRENCY), Map.entry("BACKTEST_VAR", Unit.CURRENCY),
            Map.entry("SCENARIO_LOSS", Unit.CURRENCY), Map.entry("VAR_CONTRIBUTION", Unit.CURRENCY),
            Map.entry("PNL_GAP_MAX", Unit.CURRENCY), Map.entry("PNL_GAP_RMS", Unit.CURRENCY),
            Map.entry("STRESS_PNL", Unit.CURRENCY), Map.entry("STRESS_PNL_BY_BUCKET", Unit.CURRENCY),
            Map.entry("BACKTEST_EXCEPTIONS", Unit.COUNT), Map.entry("FLOOR_HITS", Unit.COUNT),
            Map.entry("KUPIEC_LR", Unit.STATISTIC), Map.entry("KUPIEC_PVALUE", Unit.PROBABILITY),
            Map.entry("MAX_HAZARD", Unit.PER_YEAR), Map.entry("TRAFFIC_LIGHT", Unit.CODE));

    private MeasureUnits() {}

    public static String unitFor(String measure, BookCurrency currency) {
        Unit unit = REGISTRY.get(measure);
        if (unit == null) throw new IllegalArgumentException("unmapped run measure: " + measure);
        return switch (unit) {
            case CURRENCY -> currency.code();
            case CURRENCY_PER_BP -> currency.perBasisPoint();
            case BP -> "bp";
            case DECIMAL_RATE -> "decimal_rate";
            case ANNUITY_FACTOR -> "annuity_factor";
            case PER_YEAR -> "per_year";
            case PROBABILITY -> "probability";
            case STATISTIC -> "statistic";
            case COUNT -> "count";
            case CODE -> "code";
            case YEARS -> "years";
        };
    }

    public static boolean isKnownUnit(String unit, BookCurrency currency) {
        return unit != null && (unit.equals(currency.code()) || unit.equals(currency.perBasisPoint())
                || java.util.Set.of("bp", "decimal_rate", "annuity_factor", "per_year", "probability",
                "statistic", "count", "code", "years").contains(unit));
    }

    public static boolean isRegisteredMeasure(String measure) { return REGISTRY.containsKey(measure); }
}
