package dev.creditrisklab.service.runs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.creditrisklab.core.cds.CdsBootstrapper;
import dev.creditrisklab.core.cds.CdsQuote;
import dev.creditrisklab.service.limits.LimitsCatalog;
import dev.creditrisklab.service.limits.LimitsModels.LimitCheckResponse;
import dev.creditrisklab.service.limits.LimitsModels.ValueWithUnit;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import dev.creditrisklab.service.config.BookCurrency;

/** Full-book checks need locally available source data; small-book tests are data-independent. */
@Testcontainers
class FullBookGuardIntegrationTest {
    private static final LocalDate AS_OF = LocalDate.parse("2026-12-03");
    private static final Map<String, String> SERIES = Map.of("AA", "BAMLC0A2CAA", "A", "BAMLC0A3CA",
            "BBB", "BAMLC0A4CBBB", "BB", "BAMLH0A1HYBB", "B", "BAMLH0A2HYB", "CCC", "BAMLH0A3HYC");
    private static final List<String> SYNTHETIC_FILES = List.of("issuer.csv", "security.csv", "position.csv", "cds_quote.csv");
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("credit_risk_lab").withUsername("test").withPassword("test");
    private static JdbcClient jdbc;
    private static JdbcTemplate template;
    private static JsonMapper mapper;
    private static TransactionTemplate transaction;

    @BeforeAll static void migrate() {
        Assumptions.assumeTrue(fullBookResourcesPresent(),
                "data\\fred / data\\synthetic not present – full-book guard runs locally only");
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .placeholders(java.util.Map.of("bookCurrency", "USD")).load().migrate();
        jdbc = JdbcClient.create(dataSource);
        template = new JdbcTemplate(dataSource);
        transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        mapper = JsonMapper.builder().build();
    }

    @BeforeEach void clear() {
        jdbc.sql("TRUNCATE TABLE risk_result, run, position, cds_quote, spread_history, security, issuer CASCADE").update();
    }

    @Test void all750HistoricalShocksAndThreeStressesBootstrapBelowHazardCap() throws Exception {
        long started = System.nanoTime();
        Map<String, String> bucketBySecurity = new HashMap<>();
        try (var reader = resource("/data/synthetic/security.csv")) {
            String line = reader.readLine();
            while ((line = reader.readLine()) != null) {
                String[] row = line.split(",", -1);
                bucketBySecurity.put(row[0], bucket(row[3]));
            }
        }
        Map<String, List<CdsQuote>> quotes = new HashMap<>();
        try (var reader = resource("/data/synthetic/cds_quote.csv")) {
            String line = reader.readLine();
            while ((line = reader.readLine()) != null) {
                String[] row = line.split(",", -1);
                quotes.computeIfAbsent(row[0], key -> new ArrayList<>())
                        .add(new CdsQuote(Double.parseDouble(row[1]), Double.parseDouble(row[2]) / 10000.0));
            }
        }
        Map<String, Map<LocalDate, Double>> levels = new HashMap<>();
        for (var entry : SERIES.entrySet()) {
            Map<LocalDate, Double> byDate = new HashMap<>();
            try (var reader = resource("/data/fred/" + entry.getValue() + ".csv")) {
                String line = reader.readLine();
                while ((line = reader.readLine()) != null) {
                    String[] row = line.split(",", -1);
                    byDate.put(LocalDate.parse(row[0]), Double.parseDouble(row[1]));
                }
            }
            levels.put(entry.getKey(), byDate);
        }
        var dates = levels.values().stream().flatMap(map -> map.keySet().stream()).distinct().sorted().toList();
        var window = dates.subList(dates.size() - 751, dates.size());
        assertThat(window.getLast()).isEqualTo(AS_OF);
        double maximum = 0.0;
        Map<String, Integer> floorHits = new java.util.TreeMap<>();
        CdsBootstrapper bootstrapper = new CdsBootstrapper();
        for (var name : quotes.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            maximum = max(maximum, bootstrapper.bootstrap(name.getValue(), .04, .40).hazards());
        }
        for (int day = 1; day < window.size(); day++) {
            for (var name : quotes.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
                String bucket = bucketBySecurity.get(name.getKey());
                double shift = levels.get(bucket).get(window.get(day)) - levels.get(bucket).get(window.get(day - 1));
                maximum = max(maximum, bootstrapper.bootstrap(shifted(name.getValue(), shift, floorHits, bucket), .04, .40).hazards());
            }
        }
        for (double[] stress : new double[][]{{100, 300}, {25, 250}}) {
            for (var name : quotes.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
                String bucket = bucketBySecurity.get(name.getKey());
                double shift = List.of("AA", "A", "BBB").contains(bucket) ? stress[0] : stress[1];
                maximum = max(maximum, bootstrapper.bootstrap(shifted(name.getValue(), shift, floorHits, bucket), .04, .40).hazards());
            }
        }
        long elapsed = System.nanoTime() - started;
        System.out.printf("full-book guard: %d names x %d scenario days + 3 stresses; max lambda=%.8f; floor hits=%s; elapsed=%s%n",
                quotes.size(), window.size() - 1, maximum, floorHits, Duration.ofNanos(elapsed));
        assertThat(quotes).hasSize(125);
        assertThat(maximum).isLessThan(5.0);
    }

    @Test void fullBookGuardExportsAndDriftChecksPythonOracle() throws Exception {
        loadFullBookData();
        RunService service = service(4, Duration.ofMinutes(10));
        try {
            long started = System.nanoTime();
            var accepted = service.submit("var", mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"SYNTHETIC-CDS\",\"window\":500,\"backtestDays\":250}"), false);
            var done = await(service, accepted.view().runId(), Duration.ofMinutes(10));
            long elapsed = System.nanoTime() - started;
            assertThat(done.status()).isEqualTo("SUCCEEDED");
            var losses = done.results().stream().filter(r -> r.measure().equals("SCENARIO_LOSS"))
                    .sorted(java.util.Comparator.comparing(RunModels.RunResult::bucket)).toList();
            assertThat(losses).hasSize(750);
            double var99 = value(done.results(), "VAR_99", "ALL");
            double es975 = value(done.results(), "ES_975", "ALL");
            double es99 = value(done.results(), "ES_99", "ALL");
            double[] latest = losses.subList(250, 750).stream().mapToDouble(RunModels.RunResult::value).toArray();
            double[] oldest = losses.subList(0, 500).stream().mapToDouble(RunModels.RunResult::value).toArray();
            assertThat(dev.creditrisklab.core.var.HistoricalSimulation.valueAtRisk(oldest, .99))
                    .isNotEqualTo(dev.creditrisklab.core.var.HistoricalSimulation.valueAtRisk(latest, .99));
            assertThat(var99).isCloseTo(dev.creditrisklab.core.var.HistoricalSimulation.valueAtRisk(latest, .99),
                    org.assertj.core.data.Offset.offset(1e-7));
            assertThat(es975).isCloseTo(dev.creditrisklab.core.var.HistoricalSimulation.expectedShortfall(latest, .975),
                    org.assertj.core.data.Offset.offset(1e-7));
            assertThat(es99).isCloseTo(dev.creditrisklab.core.var.HistoricalSimulation.expectedShortfall(latest, .99),
                    org.assertj.core.data.Offset.offset(1e-7));
            var expectedVarDate = losses.subList(250, 750).stream()
                    .sorted(java.util.Comparator.comparingDouble(RunModels.RunResult::value).reversed()
                            .thenComparing(RunModels.RunResult::bucket))
                    .skip(dev.creditrisklab.core.var.HistoricalSimulation.tailCount(500, .99) - 1L)
                    .findFirst().orElseThrow().bucket();
            assertThat(expectedVarDate).isEqualTo("2025-04-16");
            String csv = exportCsv(losses);
            String expected = String.format(Locale.ROOT,
                    "{\"VaR_99\":%.12f,\"ES_975\":%.12f,\"ES_99\":%.12f,\"exceptions\":%.0f,\"LR\":%.12f,\"p_value\":%.12f}%n",
                    var99, es975, es99, value(done.results(), "BACKTEST_EXCEPTIONS", "ALL"),
                    value(done.results(), "KUPIEC_LR", "ALL"), value(done.results(), "KUPIEC_PVALUE", "ALL"));
            checkOrWrite(Path.of("c2_backtest_export.csv"), csv);
            checkOrWrite(Path.of("c2_backtest_expected.json"), expected);

            var stressAccepted = service.submit("stress", mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"SYNTHETIC-CDS\",\"scenarios\":[]}"), false);
            var stress = await(service, stressAccepted.view().runId(), Duration.ofSeconds(20));
            assertThat(stress.status()).isEqualTo("SUCCEEDED");
            String defaultName = new CreditRiskRunEngine(jdbc, new BookCurrency("USD")).defaultName(AS_OF, "SYNTHETIC-CDS");
            String processor = System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", System.getProperty("os.arch"));
            System.out.printf(Locale.ROOT,
                    "BUILD full book: VaR_99=%.12f ES_975=%.12f ES_99=%.12f VAR_99_SENS=%.12f ES_975_SENS=%.12f gapMax=%.12f gapRms=%.12f exceptions=%.0f LR=%.12f p=%.12f zone=%.0f maxLambda=%.12f floor=%s contribution=%s stress=%s defaultName=%s runtime=%s machine=%s/%d-CPU%n",
                    var99, es975, es99, value(done.results(), "VAR_99_SENS", "ALL"), value(done.results(), "ES_975_SENS", "ALL"),
                    value(done.results(), "PNL_GAP_MAX", "ALL"), value(done.results(), "PNL_GAP_RMS", "ALL"),
                    value(done.results(), "BACKTEST_EXCEPTIONS", "ALL"), value(done.results(), "KUPIEC_LR", "ALL"),
                    value(done.results(), "KUPIEC_PVALUE", "ALL"), value(done.results(), "TRAFFIC_LIGHT", "ALL"),
                    value(done.results(), "MAX_HAZARD", "ALL"), buckets(done.results(), "FLOOR_HITS"),
                    buckets(done.results(), "VAR_CONTRIBUTION"), stresses(stress.results()), defaultName,
                    Duration.ofNanos(elapsed), processor, Runtime.getRuntime().availableProcessors());
        } finally { service.shutdown(); }
    }

    @Test void fullBookLimitsCheckLogsEveryMeasuredValueAndTopJtdNames() throws Exception {
        loadFullBookData();
        RunService service = service(4, Duration.ofMinutes(10));
        try {
            var request = mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"SYNTHETIC-CDS\"}");
            var accepted = service.submit("var", request, false);
            var done = await(service, accepted.view().runId(), Duration.ofMinutes(10));
            assertThat(done.status()).isEqualTo("SUCCEEDED");

            LimitsCatalog catalog = new LimitsCatalog(new DefaultResourceLoader(), "classpath:limits/limits.yaml");
            catalog.afterPropertiesSet();
            var limitService = new LimitsService(catalog, service, jdbc, mapper, new BookCurrency("USD"));
            LimitCheckResponse report = limitService.checkResponse(AS_OF, "SYNTHETIC-CDS");
            assertThat(report.varRunId()).isEqualTo(done.runId());
            assertThat(report.checks()).isNotEmpty();
            for (Map<String, Object> row : report.checks()) {
                ValueWithUnit value = (ValueWithUnit) row.get("value");
                ValueWithUnit limit = (ValueWithUnit) row.get("limit");
                System.out.printf(Locale.ROOT, "LIMIT CHECK %s %s value=%.12f %s limit=%.12f %s status=%s breachId=%s%n",
                        row.get("measure"), row.get("name"), value.value(), value.unit(), limit.value(), limit.unit(),
                        row.get("status"), row.getOrDefault("breachId", "-"));
            }
            List<Map<String, Object>> topNames = report.checks().stream()
                    .filter(row -> "JTD_SINGLE_NAME".equals(row.get("measure")))
                    .sorted((left, right) -> Double.compare(
                            ((ValueWithUnit) right.get("value")).value(), ((ValueWithUnit) left.get("value")).value()))
                    .limit(3)
                    .toList();
            assertThat(topNames).hasSize(3);
            for (Map<String, Object> row : topNames) {
                System.out.printf(Locale.ROOT, "TOP JTD %s %s value=%.12f%n", row.get("name"),
                        row.get("securityName"), ((ValueWithUnit) row.get("value")).value());
            }
        } finally {
            service.shutdown();
        }
    }

    private static boolean fullBookResourcesPresent() {
        List<String> resources = new ArrayList<>();
        SERIES.values().forEach(series -> resources.add("/data/fred/" + series + ".csv"));
        SYNTHETIC_FILES.forEach(file -> resources.add("/data/synthetic/" + file));
        for (String resource : resources) {
            try (var stream = FullBookGuardIntegrationTest.class.getResourceAsStream(resource)) {
                if (stream == null) return false;
            } catch (Exception e) {
                return false;
            }
        }
        return true;
    }

    private static java.io.BufferedReader resource(String path) throws Exception {
        var stream = FullBookGuardIntegrationTest.class.getResourceAsStream(path);
        if (stream == null) throw new IllegalStateException("missing test data resource " + path);
        return new java.io.BufferedReader(new java.io.InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static String bucket(String rating) {
        return switch (rating) {
            case "AAA", "AA" -> "AA";
            case "A" -> "A";
            case "BBB" -> "BBB";
            case "BB" -> "BB";
            case "B" -> "B";
            default -> "CCC";
        };
    }

    private static List<CdsQuote> shifted(List<CdsQuote> quotes, double shiftBp,
                                          Map<String, Integer> floorHits, String bucket) {
        List<CdsQuote> result = new ArrayList<>();
        for (CdsQuote quote : quotes) {
            double raw = quote.spreadDecimal() + shiftBp / 10000.0;
            if (raw < .0001) floorHits.merge(bucket, 1, Integer::sum);
            result.add(new CdsQuote(quote.tenorYears(), Math.max(.0001, raw)));
        }
        return result;
    }

    private static double max(double current, double[] values) {
        for (double value : values) current = Math.max(current, value);
        return current;
    }

    private RunService service(int workers, Duration maxRuntime) {
        var currency = new BookCurrency("USD");
        var varHandler = new VarRunHandler(mapper, jdbc, currency);
        var stressHandler = new StressRunHandler(mapper, jdbc, currency);
        return new RunService(jdbc, mapper, transaction, List.of(varHandler, stressHandler), currency, workers, 16,
                Duration.ofSeconds(1), Duration.ofSeconds(30), Duration.ofSeconds(20), maxRuntime);
    }

    private static RunModels.RunView await(RunService service, String id, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        RunModels.RunView view;
        do {
            view = service.get(id);
            if (!"RUNNING".equals(view.status())) return view;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("run did not finish within " + timeout + ": " + id);
    }

    private static double value(List<RunModels.RunResult> results, String measure, String bucket) {
        return results.stream().filter(r -> r.measure().equals(measure) && r.bucket().equals(bucket))
                .mapToDouble(RunModels.RunResult::value).findFirst().orElseThrow();
    }

    private static String exportCsv(List<RunModels.RunResult> losses) {
        StringBuilder csv = new StringBuilder("date,loss\n");
        for (var row : losses) csv.append(row.bucket()).append(',').append(String.format(Locale.ROOT, "%.12f", row.value())).append('\n');
        return csv.toString();
    }

    private static void checkOrWrite(Path relative, String value) throws Exception {
        Path repository = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (repository != null && !Files.isDirectory(repository.resolve("pipelines"))) repository = repository.getParent();
        if (repository == null) throw new IllegalStateException("cannot locate repository pipelines directory");
        Path root = repository.resolve("pipelines/tests/fixtures");
        Files.createDirectories(root);
        Path file = root.resolve(relative);
        if (Boolean.getBoolean("c2.regenerate")) {
            Files.writeString(file, value, StandardCharsets.UTF_8);
        } else {
            assertThat(Files.readString(file, StandardCharsets.UTF_8)).as("committed C2 oracle " + file).isEqualTo(value);
        }
    }

    private static String buckets(List<RunModels.RunResult> results, String measure) {
        return results.stream().filter(r -> r.measure().equals(measure))
                .collect(java.util.stream.Collectors.toMap(RunModels.RunResult::bucket, RunModels.RunResult::value,
                        (a, b) -> a, java.util.TreeMap::new)).toString();
    }

    private static String stresses(List<RunModels.RunResult> results) {
        return results.stream().filter(r -> r.measure().equals("STRESS_PNL"))
                .collect(java.util.stream.Collectors.toMap(RunModels.RunResult::bucket, RunModels.RunResult::value,
                        (a, b) -> a, java.util.TreeMap::new)).toString();
    }

    private static void loadFullBookData() throws Exception {
        List<String[]> issuers = csv("/data/synthetic/issuer.csv");
        template.batchUpdate("INSERT INTO issuer(issuer_id,name,country_code) VALUES (?,?,?)", issuers, 500,
                (ps, row) -> { ps.setString(1, row[0]); ps.setString(2, row[1]); ps.setString(3, row[2].isBlank() ? null : row[2]); });
        List<String[]> securities = csv("/data/synthetic/security.csv");
        template.batchUpdate("INSERT INTO security(security_id,issuer_id,name,rating,sector,valid_from,valid_to) VALUES (?,?,?,?,?,?,?::date)", securities, 500,
                (ps, row) -> { ps.setString(1, row[0]); ps.setString(2, row[1]); ps.setString(3, row[2]); ps.setString(4, row[3]); ps.setString(5, row[4]); ps.setObject(6, LocalDate.parse(row[5])); ps.setString(7, row[6]); });
        List<String[]> positions = csv("/data/synthetic/position.csv");
        template.batchUpdate("INSERT INTO position(position_id,book,security_id,side,notional,coupon_bp,as_of) VALUES (?,?,?,?,?,?,?)", positions, 500,
                (ps, row) -> { ps.setString(1, row[0]); ps.setString(2, row[1]); ps.setString(3, row[2]); ps.setString(4, row[3]); ps.setBigDecimal(5, new java.math.BigDecimal(row[4])); ps.setBigDecimal(6, new java.math.BigDecimal(row[5])); ps.setObject(7, LocalDate.parse(row[6])); });
        List<String[]> quotes = csv("/data/synthetic/cds_quote.csv");
        template.batchUpdate("INSERT INTO cds_quote(security_id,tenor_years,spread_bp,as_of) VALUES (?,?,?,?)", quotes, 1000,
                (ps, row) -> { ps.setString(1, row[0]); ps.setInt(2, Integer.parseInt(row[1])); ps.setBigDecimal(3, new java.math.BigDecimal(row[2])); ps.setObject(4, LocalDate.parse(row[3])); });
        List<HistorySeed> history = new ArrayList<>();
        for (String series : SERIES.values()) for (String[] row : csv("/data/fred/" + series + ".csv"))
            history.add(new HistorySeed(series, LocalDate.parse(row[0]), Double.parseDouble(row[1])));
        template.batchUpdate("INSERT INTO spread_history(series_id,date,oas_bp) VALUES (?,?,?)", history, 1000,
                (ps, row) -> { ps.setString(1, row.series()); ps.setObject(2, row.date()); ps.setDouble(3, row.value()); });
    }

    private static List<String[]> csv(String resource) throws Exception {
        try (var reader = resource(resource)) {
            reader.readLine();
            List<String[]> rows = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) rows.add(line.split(",", -1));
            return rows;
        }
    }

    private record HistorySeed(String series, LocalDate date, double value) {}
}
