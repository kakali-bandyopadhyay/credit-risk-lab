package dev.creditrisklab.service.runs;

import dev.creditrisklab.service.config.BookCurrency;
import dev.creditrisklab.service.limits.LimitsCatalog;
import dev.creditrisklab.service.limits.LimitsModels.BookSummaryResponse;
import dev.creditrisklab.service.limits.LimitsModels.LimitCheckResponse;
import dev.creditrisklab.service.limits.LimitsModels.LimitsResponse;
import dev.creditrisklab.service.limits.LimitsModels.ValueWithUnit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class LimitsService {
    private static final List<String> IG_RATINGS = List.of("AA", "A", "BBB");
    private static final List<String> HY_RATINGS = List.of("BB", "B", "CCC");

    private final LimitsCatalog catalog;
    private final RunService runs;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final BookCurrency currency;

    public LimitsService(LimitsCatalog catalog, RunService runs, JdbcClient jdbc, JsonMapper json, BookCurrency currency) {
        this.catalog = catalog;
        this.runs = runs;
        this.jdbc = jdbc;
        this.json = json;
        this.currency = currency;
    }

    public LimitsResponse limits(LocalDate asOf, String book) {
        LimitsCatalog.LimitValues limits = limitsFor(book);
        Map<String, ValueWithUnit> values = Map.of(
                "VAR_99", money(limits.var_limit(), currency.code()),
                "ES_975", money(limits.es_limit(), currency.code()),
                "HY_CS01", money(limits.hy_cs01_limit(), currency.perBasisPoint()),
                "IG_CS01", money(limits.ig_cs01_limit(), currency.perBasisPoint()),
                "JTD_SINGLE_NAME", money(limits.jtd_single_name_limit(), currency.code()));
        return new LimitsResponse(asOf, book, catalog.version(), values);
    }

    public Check check(LocalDate asOf, String book) {
        LimitsCatalog.LimitValues limits = limitsFor(book);
        CreditRiskRunEngine.BookMeasures measures = new CreditRiskRunEngine(jdbc, currency).bookMeasures(asOf, book);
        ObjectNode request = json.createObjectNode();
        request.put("asOf", asOf.toString());
        request.put("book", book);
        String runId = runs.canonicalRunId("var", request);
        RunModels.RunView run = runs.findRun(runId);
        if (run == null || !"SUCCEEDED".equals(run.status())) {
            throw new MissingVarRunException(runId, run == null ? "MISSING" : run.status());
        }

        List<CheckRow> rows = new ArrayList<>();
        add(rows, asOf, book, "VAR_99", "BOOK", value(run, "VAR_99"), limits.var_limit(), currency.code());
        add(rows, asOf, book, "ES_975", "BOOK", value(run, "ES_975"), limits.es_limit(), currency.code());
        add(rows, asOf, book, "IG_CS01", "IG", measures.igCs01(), limits.ig_cs01_limit(), currency.perBasisPoint());
        add(rows, asOf, book, "HY_CS01", "HY", measures.hyCs01(), limits.hy_cs01_limit(), currency.perBasisPoint());
        measures.jtdLossesByName().forEach((securityId, loss) -> add(rows, asOf, book, "JTD_SINGLE_NAME",
                securityId, loss, limits.jtd_single_name_limit(), currency.code(), measures.securityNames().get(securityId)));
        return new Check(asOf, book, catalog.version(), runId, rows, measures);
    }

    public LimitCheckResponse checkResponse(LocalDate asOf, String book) {
        Check check = check(asOf, book);
        List<Map<String, Object>> checks = check.rows().stream().map(CheckRow::toMap).toList();
        List<Map<String, Object>> breaches = check.rows().stream()
                .filter(row -> row.breachId() != null)
                .map(CheckRow::toMap)
                .toList();
        return new LimitCheckResponse(asOf, book, check.limitsVersion(), check.varRunId(), checks, breaches);
    }

    public Map<String, Object> contributions(LocalDate asOf, String book, String breachId) {
        Check check = check(asOf, book);
        CheckRow breachedRow = check.rows().stream()
                .filter(row -> breachId.equals(row.breachId()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "breach not found"));
        if ("ES_975".equals(breachedRow.measure())) {
            return Map.of("available", false, "reason", "ES contribution not computed in v0.1");
        }

        List<CreditRiskRunEngine.PositionMeasure> positions = check.bookMeasures().positions();
        List<Driver> drivers = new ArrayList<>();
        if ("VAR_99".equals(breachedRow.measure())) {
            addVarDrivers(check.varRunId(), drivers);
        } else if (breachedRow.measure().endsWith("CS01")) {
            addCs01Drivers(positions, breachedRow, drivers);
        } else {
            addJtdDrivers(positions, breachedRow, drivers);
        }
        List<Map<String, Object>> ranked = new ArrayList<>();
        int rank = 1;
        for (Driver driver : drivers) {
            ranked.add(Map.of("rank", count(rank++), "driver", driver.name(), "contribution", driver.value()));
        }
        return Map.of("available", true, "drivers", ranked);
    }

    private void addVarDrivers(String runId, List<Driver> drivers) {
        RunModels.RunView run = runs.findRun(runId);
        run.results().stream()
                .filter(result -> "VAR_CONTRIBUTION".equals(result.measure()))
                .sorted(Comparator.comparingDouble(RunModels.RunResult::value).reversed()
                        .thenComparing(RunModels.RunResult::bucket))
                .forEach(result -> drivers.add(new Driver(
                        result.bucket(), money(result.value(), currency.code()))));
    }

    private void addCs01Drivers(
            List<CreditRiskRunEngine.PositionMeasure> positions,
            CheckRow breachedRow,
            List<Driver> drivers) {
        List<String> ratings = "IG".equals(breachedRow.name()) ? IG_RATINGS : HY_RATINGS;
        positions.stream()
                .filter(position -> ratings.contains(position.bucket()))
                .collect(java.util.stream.Collectors.groupingBy(
                        CreditRiskRunEngine.PositionMeasure::securityId,
                        TreeMap::new,
                        java.util.stream.Collectors.summingDouble(CreditRiskRunEngine.PositionMeasure::cs01)))
                .entrySet().stream()
                .sorted((left, right) -> {
                    int magnitude = Double.compare(Math.abs(right.getValue()), Math.abs(left.getValue()));
                    return magnitude == 0 ? left.getKey().compareTo(right.getKey()) : magnitude;
                })
                .forEach(entry -> drivers.add(new Driver(
                        entry.getKey(), money(entry.getValue(), currency.perBasisPoint()))));
    }

    private void addJtdDrivers(
            List<CreditRiskRunEngine.PositionMeasure> positions,
            CheckRow breachedRow,
            List<Driver> drivers) {
        positions.stream()
                .filter(position -> position.securityId().equals(breachedRow.name()))
                .sorted(Comparator.comparingDouble(CreditRiskRunEngine.PositionMeasure::jtdLoss).reversed())
                .forEach(position -> drivers.add(new Driver(
                        position.positionId(), money(position.jtdLoss(), currency.code()))));
    }

    public BookSummaryResponse summary(LocalDate asOf, String book) {
        CreditRiskRunEngine.BookMeasures measures = new CreditRiskRunEngine(jdbc, currency).bookMeasures(asOf, book);
        return new BookSummaryResponse(asOf, book, count(measures.positionCount()),
                money(measures.igCs01() + measures.hyCs01(), currency.perBasisPoint()),
                money(measures.igCs01(), currency.perBasisPoint()),
                money(measures.hyCs01(), currency.perBasisPoint()),
                money(measures.grossNotional(), currency.code()));
    }

    private LimitsCatalog.LimitValues limitsFor(String book) {
        LimitsCatalog.LimitValues limits = catalog.forBook(book);
        if (limits == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown book");
        }
        return limits;
    }

    private void add(
            List<CheckRow> rows,
            LocalDate asOf,
            String book,
            String measure,
            String name,
            double value,
            double limit,
            String unit) {
        add(rows, asOf, book, measure, name, value, limit, unit, null);
    }

    private void add(
            List<CheckRow> rows,
            LocalDate asOf,
            String book,
            String measure,
            String name,
            double value,
            double limit,
            String unit,
            String securityName) {
        double measured = measure.endsWith("CS01") ? Math.abs(value) : value;
        boolean breach = measured > limit;
        String breachId = breach
                ? "br_" + sha256(String.join("|", asOf.toString(), book, catalog.version(), measure, name)).substring(0, 20)
                : null;
        rows.add(new CheckRow(measure, name, breach ? "BREACH" : "OK", money(value, unit), money(limit, unit),
                breach ? money(measured - limit, unit) : null, breachId, securityName));
    }

    private double value(RunModels.RunView run, String measure) {
        return run.results().stream()
                .filter(result -> result.measure().equals(measure) && "BOOK".equals(result.positionId()))
                .mapToDouble(RunModels.RunResult::value)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("successful var run missing " + measure));
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static ValueWithUnit money(double value, String unit) {
        return new ValueWithUnit(value, unit);
    }

    private static ValueWithUnit count(long value) {
        return new ValueWithUnit(value, "count");
    }

    public record Check(
            LocalDate asOf,
            String book,
            String limitsVersion,
            String varRunId,
            List<CheckRow> rows,
            CreditRiskRunEngine.BookMeasures bookMeasures) {}

    private record Driver(String name, ValueWithUnit value) {}

    private record CheckRow(
            String measure,
            String name,
            String status,
        ValueWithUnit value,
        ValueWithUnit limit,
        ValueWithUnit excess,
            String breachId,
            String securityName) {
        Map<String, Object> toMap() {
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            result.put("measure", measure);
            result.put("name", name);
            result.put("status", status);
            result.put("value", value);
            result.put("limit", limit);
            if (excess != null) {
                result.put("excess", excess);
            }
            if (breachId != null) {
                result.put("breachId", breachId);
            }
            if (securityName != null) {
                result.put("securityName", securityName);
            }
            return result;
        }
    }

    public static final class MissingVarRunException extends RuntimeException {
        public final String runId;
        public final String status;

        MissingVarRunException(String runId, String status) {
            super("submit POST /api/v1/var/runs first");
            this.runId = runId;
            this.status = status;
        }
    }
}
