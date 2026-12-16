package dev.creditrisklab.service.runs;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import dev.creditrisklab.service.config.BookCurrency;

/** Small deterministic PostgreSQL book tests exercise async persistence and error fencing. */
@Testcontainers
class CreditRiskRunIntegrationTest {
    private static final LocalDate AS_OF = LocalDate.parse("2026-12-03");
    private static final List<String> BUCKETS = List.of("AA", "A", "BBB", "BB", "B", "CCC");
    private static final Map<String, String> SERIES = Map.of("AA", "BAMLC0A2CAA", "A", "BAMLC0A3CA",
            "BBB", "BAMLC0A4CBBB", "BB", "BAMLH0A1HYBB", "B", "BAMLH0A2HYB", "CCC", "BAMLH0A3HYC");
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("credit_risk_lab").withUsername("test").withPassword("test");
    private static JdbcClient jdbc;
    private static JdbcTemplate template;
    private static JsonMapper mapper;
    private static TransactionTemplate transaction;

    @BeforeAll static void migrate() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .placeholders(Map.of("bookCurrency", "USD")).load().migrate();
        jdbc = JdbcClient.create(dataSource);
        template = new JdbcTemplate(dataSource);
        transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        mapper = JsonMapper.builder().build();
    }

    @BeforeEach void clear() {
        jdbc.sql("TRUNCATE TABLE risk_result, run, position, cds_quote, spread_history, security, issuer CASCADE").update();
    }

    @Test void asyncVarPersistsAllMeasuresAndContributions() throws Exception {
        seed("TEST", 760, null, null, false);
        RunService service = service(4);
        try {
            var accepted = service.submit("var", mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"TEST\",\"window\":500,\"backtestDays\":250}"), false);
            assertThat(accepted.accepted()).isTrue();
            RunModels.RunView done = await(service, accepted.view().runId());
            assertThat(done.status()).isEqualTo("SUCCEEDED");
            assertThat(done.results()).allSatisfy(r -> assertThat(r.unit()).isEqualTo(MeasureUnits.unitFor(r.measure(), new BookCurrency("USD"))));
            assertThat(done.results()).extracting(RunModels.RunResult::measure)
                    .contains("VAR_99", "ES_975", "ES_99", "VAR_99_SENS", "ES_975_SENS", "PNL_GAP_MAX",
                            "PNL_GAP_RMS", "BACKTEST_EXCEPTIONS", "KUPIEC_LR", "KUPIEC_PVALUE", "TRAFFIC_LIGHT", "MAX_HAZARD");
            assertThat(done.results().stream().filter(r -> r.measure().equals("SCENARIO_LOSS"))).hasSize(750);
            assertThat(done.results().stream().filter(r -> r.measure().equals("BACKTEST_VAR"))).hasSize(250);
            double var = value(done.results(), "VAR_99", "ALL");
            double contribution = done.results().stream().filter(r -> r.measure().equals("VAR_CONTRIBUTION"))
                    .mapToDouble(RunModels.RunResult::value).sum();
            assertThat(contribution).isCloseTo(var, org.assertj.core.data.Offset.offset(1e-7));
            assertThat(jdbc.sql("SELECT count(*) FROM var_contribution_by_bucket WHERE run_id = :id")
                    .param("id", done.runId()).query(Integer.class).single()).isEqualTo(6);
        } finally { service.shutdown(); }
    }

    @Test void headlineVarIsIndependentOfBacktestLength() throws Exception {
        seed("TEST", 760, null, null, false);
        for (int daysAgo : List.of(700, 690, 680, 670, 660, 650)) {
            jdbc.sql("UPDATE spread_history SET oas_bp = oas_bp + 2000 WHERE date = :date")
                    .param("date", AS_OF.minusDays(daysAgo)).update();
        }
        RunService service = service(4);
        try {
            var noBacktest = service.submit("var", mapper.readTree(
                    "{\"asOf\":\"2026-12-03\",\"book\":\"TEST\",\"window\":500,\"backtestDays\":0}"), false);
            var withBacktest = service.submit("var", mapper.readTree(
                    "{\"asOf\":\"2026-12-03\",\"book\":\"TEST\",\"window\":500,\"backtestDays\":250}"), false);
            var noBacktestDone = await(service, noBacktest.view().runId());
            var withBacktestDone = await(service, withBacktest.view().runId());
            assertThat(noBacktestDone.status()).isEqualTo("SUCCEEDED");
            assertThat(withBacktestDone.status()).isEqualTo("SUCCEEDED");
            var scenarioLosses = withBacktestDone.results().stream()
                    .filter(r -> r.measure().equals("SCENARIO_LOSS"))
                    .sorted(java.util.Comparator.comparing(RunModels.RunResult::bucket)).toList();
            assertThat(scenarioLosses).hasSize(750);
            double[] latest = scenarioLosses.subList(250, 750).stream()
                    .mapToDouble(RunModels.RunResult::value).toArray();
            double[] oldest = scenarioLosses.subList(0, 500).stream()
                    .mapToDouble(RunModels.RunResult::value).toArray();
            double expectedVar = dev.creditrisklab.core.var.HistoricalSimulation.valueAtRisk(latest, .99);
            double expectedEs975 = dev.creditrisklab.core.var.HistoricalSimulation.expectedShortfall(latest, .975);
            double expectedEs99 = dev.creditrisklab.core.var.HistoricalSimulation.expectedShortfall(latest, .99);
            for (String measure : List.of("VAR_99", "ES_975", "ES_99")) {
                double noBacktestValue = value(noBacktestDone.results(), measure, "ALL");
                double withBacktestValue = value(withBacktestDone.results(), measure, "ALL");
                assertThat(noBacktestValue).isCloseTo(withBacktestValue,
                        org.assertj.core.data.Offset.offset(1e-7));
                double expected = switch (measure) {
                    case "VAR_99" -> expectedVar;
                    case "ES_975" -> expectedEs975;
                    default -> expectedEs99;
                };
                assertThat(withBacktestValue).isCloseTo(expected,
                        org.assertj.core.data.Offset.offset(1e-7));
            }
            double oldestVar = dev.creditrisklab.core.var.HistoricalSimulation.valueAtRisk(oldest, .99);
            assertThat(Math.abs(oldestVar - expectedVar)).isGreaterThan(1.0);
        } finally { service.shutdown(); }
    }

    @Test void workerCountsProduceBitIdenticalRows() throws Exception {
        seed("WORKER_ONE", 760, null, null, false);
        seed("WORKER_FOUR", 760, null, null, false, false);
        var request1 = mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"WORKER_ONE\",\"window\":250,\"backtestDays\":0}");
        var request4 = mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"WORKER_FOUR\",\"window\":250,\"backtestDays\":0}");
        RunService one = service(1), four = service(4);
        try {
            var run1 = one.submit("var", request1, false);
            var run4 = four.submit("var", request4, false);
            List<RunModels.RunResult> a = await(one, run1.view().runId()).results();
            List<RunModels.RunResult> b = await(four, run4.view().runId()).results();
            assertThat(a).hasSameSizeAs(b);
            for (int i = 0; i < a.size(); i++) {
                var left = a.get(i); var right = b.get(i);
                assertThat(left.measure()).isEqualTo(right.measure());
                assertThat(left.bucket()).isEqualTo(right.bucket());
                assertThat(left.positionId()).isEqualTo(right.positionId());
                assertThat(Double.doubleToLongBits(left.value())).isEqualTo(Double.doubleToLongBits(right.value()));
            }
        } finally { one.shutdown(); four.shutdown(); }
    }

    @Test void stressRunReturnsAllThreeScenariosAndLargestJtdDefault() throws Exception {
        seed("TEST", 760, null, null, false);
        RunService service = service(2);
        try {
            var accepted = service.submit("stress", mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"TEST\"}"), false);
            var done = await(service, accepted.view().runId());
            assertThat(done.status()).isEqualTo("SUCCEEDED");
            assertThat(done.results()).allSatisfy(r -> assertThat(r.unit()).isEqualTo(MeasureUnits.unitFor(r.measure(), new BookCurrency("USD"))));
            assertThat(done.results().stream().filter(r -> r.measure().equals("STRESS_PNL")))
                    .extracting(RunModels.RunResult::bucket)
                    .containsExactlyInAnyOrder("IG100_HY300", "DECOMP_IG25_HY250", "DEFAULT_LARGEST_JTD_LOSS");
            assertThat(new CreditRiskRunEngine(jdbc, new BookCurrency("USD")).defaultName(AS_OF, "TEST")).isNotBlank();
        } finally { service.shutdown(); }
    }

    @Test void insufficientAndMissingHistoryFailWithoutPartialResults() throws Exception {
        seed("SHORT", 100, null, null, false);
        RunService service = service(2);
        try {
            var shortRun = service.submit("var", mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"SHORT\",\"window\":250,\"backtestDays\":0}"), false);
            var failed = await(service, shortRun.view().runId());
            assertThat(failed.status()).isEqualTo("FAILED");
            assertThat(failed.problem().toString()).contains("insufficient history", "found 99", "need 250");
            assertThat(jdbc.sql("SELECT count(*) FROM risk_result WHERE run_id = :id").param("id", failed.runId()).query(Integer.class).single()).isZero();
        } finally { service.shutdown(); }

        clear();
        seed("GAP", 760, "A", AS_OF.minusDays(100), false);
        service = service(2);
        try {
            var missing = service.submit("var", mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"GAP\",\"window\":250,\"backtestDays\":0}"), false);
            var failed = await(service, missing.view().runId());
            assertThat(failed.status()).isEqualTo("FAILED");
            assertThat(failed.problem().toString()).contains(SERIES.get("A"), AS_OF.minusDays(100).toString());
            assertThat(jdbc.sql("SELECT count(*) FROM risk_result WHERE run_id = :id").param("id", failed.runId()).query(Integer.class).single()).isZero();
        } finally { service.shutdown(); }
    }

    @Test void steepShockFailureNamesScenarioSecurityAndTenor() throws Exception {
        seed("FAIL", 760, null, null, true);
        RunService service = service(2);
        try {
            var request = mapper.readTree("{\"asOf\":\"2026-12-03\",\"book\":\"FAIL\",\"window\":250,\"backtestDays\":0}");
            var submitted = service.submit("var", request, false);
            var failed = await(service, submitted.view().runId());
            assertThat(failed.status()).isEqualTo("FAILED");
            assertThat(failed.problem().toString()).contains(AS_OF.toString(), "SEC-001", "tenor");
            assertThat(jdbc.sql("SELECT count(*) FROM risk_result WHERE run_id = :id").param("id", failed.runId()).query(Integer.class).single()).isZero();
        } finally { service.shutdown(); }
    }

    private static RunService service(int workers) {
        return service(workers, Duration.ofMinutes(2));
    }

    private static RunService service(int workers, Duration maxRuntime) {
        var currency = new BookCurrency("USD");
        var varHandler = new VarRunHandler(mapper, jdbc, currency);
        var stressHandler = new StressRunHandler(mapper, jdbc, currency);
        return new RunService(jdbc, mapper, transaction, List.of(varHandler, stressHandler), currency, workers, 16,
                Duration.ofSeconds(1), Duration.ofSeconds(30), Duration.ofSeconds(20), maxRuntime);
    }

    private static RunModels.RunView await(RunService service, String id) throws InterruptedException {
        return await(service, id, Duration.ofMillis(14_500));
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

    private static void seed(String book, int days, String missingBucket, LocalDate missingDate, boolean steep) {
        seed(book, days, missingBucket, missingDate, steep, true);
    }

    private static void seed(String book, int days, String missingBucket, LocalDate missingDate,
                             boolean steep, boolean includeHistory) {
        String issuerId = book + "-ISS";
        jdbc.sql("INSERT INTO issuer(issuer_id,name,country_code) VALUES (:id,:name,'US')")
                .params(Map.of("id", issuerId, "name", "Issuer test")).update();
        List<String> ratings = List.of("AA", "A", "BBB", "BB", "B");
        List<SecuritySeed> securitySeeds = new ArrayList<>();
        List<PositionSeed> positionSeeds = new ArrayList<>();
        List<QuoteSeed> quoteSeeds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String security = String.format("%s-SEC-%03d", book, i + 1);
            securitySeeds.add(new SecuritySeed(security, issuerId, "Test security " + (i + 1), ratings.get(i), AS_OF.minusDays(1000)));
            positionSeeds.add(new PositionSeed(book + "-POS-" + String.format("%03d", i + 1), book, security,
                    i % 2 == 0 ? "BUYER" : "SELLER", AS_OF));
            double[] spreads = steep && i == 0 ? new double[]{500, 600, 700, 800, 900}
                    : new double[]{60, 80, 100, 110, 120};
            for (int q = 0; q < 5; q++) {
                quoteSeeds.add(new QuoteSeed(security, new int[]{1, 3, 5, 7, 10}[q], spreads[q], AS_OF));
            }
        }
        template.batchUpdate("INSERT INTO security(security_id,issuer_id,name,rating,sector,valid_from,valid_to) VALUES (?,?,?,?,'Test',?,'infinity')",
                securitySeeds, 100, (ps, row) -> { ps.setString(1, row.id()); ps.setString(2, row.issuer()); ps.setString(3, row.name()); ps.setString(4, row.rating()); ps.setObject(5, row.from()); });
        template.batchUpdate("INSERT INTO position(position_id,book,security_id,side,notional,coupon_bp,as_of) VALUES (?,?,?, ?,10000000,100,?)",
                positionSeeds, 100, (ps, row) -> { ps.setString(1, row.id()); ps.setString(2, row.book()); ps.setString(3, row.security()); ps.setString(4, row.side()); ps.setObject(5, row.asOf()); });
        template.batchUpdate("INSERT INTO cds_quote(security_id,tenor_years,spread_bp,as_of) VALUES (?,?,?,?)",
                quoteSeeds, 100, (ps, row) -> { ps.setString(1, row.security()); ps.setInt(2, row.tenor()); ps.setDouble(3, row.spread()); ps.setObject(4, row.asOf()); });
        if (includeHistory) {
            LocalDate first = AS_OF.minusDays(days - 1L);
            List<HistorySeed> histories = new ArrayList<>();
            for (int i = 0; i < days; i++) {
                LocalDate date = first.plusDays(i);
                for (int b = 0; b < BUCKETS.size(); b++) {
                    String bucket = BUCKETS.get(b);
                    if (bucket.equals(missingBucket) && date.equals(missingDate)) continue;
                    double level = 50 + b * 10 + i * .01;
                    if (steep && bucket.equals("AA") && date.equals(AS_OF)) level += 3500;
                    histories.add(new HistorySeed(SERIES.get(bucket), date, level));
                }
            }
            template.batchUpdate("INSERT INTO spread_history(series_id,date,oas_bp) VALUES (?,?,?)", histories, 1000,
                    (ps, row) -> { ps.setString(1, row.series()); ps.setObject(2, row.date()); ps.setDouble(3, row.value()); });
        }
    }

    private record SecuritySeed(String id, String issuer, String name, String rating, LocalDate from) {}
    private record PositionSeed(String id, String book, String security, String side, LocalDate asOf) {}
    private record QuoteSeed(String security, int tenor, double spread, LocalDate asOf) {}
    private record HistorySeed(String series, LocalDate date, double value) {}
}
