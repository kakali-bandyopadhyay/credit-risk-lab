package dev.creditrisklab.service;

import dev.creditrisklab.service.runs.ControlledRunHandler;
import dev.creditrisklab.service.security.BitemporalSecurityRepository;
import dev.creditrisklab.service.security.SecurityTimelineEntry;
import dev.creditrisklab.service.security.SecurityVersion;
import dev.creditrisklab.service.runs.RunService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import({FakeRunHandlerConfiguration.class, RunLifecycleIntegrationTest.FixedClockConfig.class})
@TestMethodOrder(OrderAnnotation.class)
class RunLifecycleIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("credit_risk_lab").withUsername("test").withPassword("test");
    @Container static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        properties.add("crl.runs.workers", () -> 1);
        properties.add("crl.runs.queue", () -> 1);
        properties.add("crl.runs.heartbeat", () -> "300ms");
        properties.add("crl.runs.stale", () -> "1500ms");
        properties.add("crl.runs.max-queue-wait", () -> "3s");
        properties.add("crl.runs.max-runtime", () -> "12s");
    }

    @TestConfiguration static class FixedClockConfig {
        @Bean @Primary Clock fixedClock() { return Clock.fixed(Instant.parse("2026-12-10T00:00:00Z"), ZoneOffset.UTC); }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired @Qualifier("varRunHandler") ControlledRunHandler varHandler;
    @Autowired @Qualifier("stressRunHandler") ControlledRunHandler stressHandler;
    @Autowired RedisConnectionFactory redisConnectionFactory;
    @Autowired BitemporalSecurityRepository securities;
    @Autowired MeterRegistry meters;
    @Autowired RunService runService;

    @BeforeEach void clean() {
        varHandler.reset(); stressHandler.reset();
        jdbc.execute("TRUNCATE risk_result, run, cds_curve, position, cds_quote, spread_history, clo_loan, security, issuer");
        redisConnectionFactory.getConnection().serverCommands().flushDb();
    }

    @AfterEach void releaseHandlers() {
        varHandler.releaseAll(); stressHandler.releaseAll();
        await().atMost(Duration.ofSeconds(4)).pollInterval(Duration.ofMillis(50))
                .until(() -> jdbc.queryForObject("SELECT count(*) FROM run WHERE status='RUNNING'", Integer.class) == 0);
    }

    @Test @Order(1)
    void noHandlerReturns501BeforeLookupOrAdmissionAndInsertsNoRow() throws Exception {
        postRun("/api/v1/var/runs", "{\"key\":\"unhandled-cap-1\",\"mode\":\"block\"}").andExpect(status().isAccepted());
        assertThat(varHandler.entered("unhandled-cap-1", 1).await(2, TimeUnit.SECONDS)).isTrue();
        postRun("/api/v1/var/runs", "{\"key\":\"unhandled-cap-2\",\"mode\":\"success\"}").andExpect(status().isAccepted());
        String payload = "{\"key\":\"unhandled\",\"mode\":\"success\"}";
        postRun("/api/v1/clo/runs", payload).andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.type").value("urn:crl:problem:not-implemented"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run WHERE kind='clo'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run WHERE kind='clo'", Integer.class)).isZero();
        varHandler.releaseAll();
    }

    @Test @Order(2)
    void newRunReturns202LocationAndPollingReturnsResultsEvenIfClientDoesNotPollImmediately() throws Exception {
        String payload = "{\"key\":\"submit-poll\",\"mode\":\"success\"}";
        var response = postRun("/api/v1/var/runs", payload).andExpect(status().isAccepted())
                .andExpect(header().exists("Location")).andExpect(jsonPath("$.status").value("RUNNING"))
                .andReturn().getResponse();
        String location = response.getHeader("Location");
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
                mvc.perform(get(location)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
                        .andExpect(jsonPath("$.results[0].positionId").value("submit-poll")));
    }

    @Test @Order(3)
    void sameRequestToDifferentRunKindsHasDifferentIds() throws Exception {
        String body = "{\"key\":\"kind-hash\",\"mode\":\"success\"}";
        String varId = postRun("/api/v1/var/runs", body).andReturn().getResponse().getContentAsString();
        String stressId = postRun("/api/v1/stress/runs", body).andReturn().getResponse().getContentAsString();
        assertThat(jsonField(varId, "runId")).isNotEqualTo(jsonField(stressId, "runId"));
    }

    @Test @Order(4)
    void concurrentDuplicatePostUsesOneExecutionAndSameLocation() throws Exception {
        String body = "{\"key\":\"concurrent\",\"mode\":\"block\"}";
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); return mvc.perform(post("/api/v1/var/runs").contentType(MediaType.APPLICATION_JSON).content(body)).andReturn(); });
            var b = pool.submit(() -> { start.await(); return mvc.perform(post("/api/v1/var/runs").contentType(MediaType.APPLICATION_JSON).content(body)).andReturn(); });
            start.countDown();
            var first = a.get(5, TimeUnit.SECONDS).getResponse();
            var second = b.get(5, TimeUnit.SECONDS).getResponse();
            assertThat(first.getStatus()).isEqualTo(202);
            assertThat(second.getStatus()).isEqualTo(202);
            assertThat(first.getHeader("Location")).isEqualTo(second.getHeader("Location"));
        }
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
                assertThat(varHandler.calls("concurrent")).isEqualTo(1));
        Thread.sleep(500);
        assertThat(varHandler.calls("concurrent")).isEqualTo(1);
        varHandler.release("concurrent");
    }

    @Test @Order(5)
    void admissionRejectsThirdRunWith503ButDuplicatesNeverNeedASlot() throws Exception {
        postRun("/api/v1/var/runs", "{\"key\":\"cap-1\",\"mode\":\"block\"}").andExpect(status().isAccepted());
        assertThat(varHandler.entered("cap-1", 1).await(2, TimeUnit.SECONDS)).isTrue();
        postRun("/api/v1/var/runs", "{\"key\":\"cap-2\",\"mode\":\"block\"}").andExpect(status().isAccepted());
        postRun("/api/v1/var/runs", "{\"key\":\"cap-3\",\"mode\":\"success\"}")
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.type").value("urn:crl:problem:run-capacity"));
        postRun("/api/v1/var/runs", "{\"key\":\"cap-1\",\"mode\":\"block\"}").andExpect(status().isAccepted());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run", Integer.class)).isEqualTo(2);
        varHandler.releaseAll(); varHandler.release("cap-2");
    }

    @Test @Order(6)
    void queuedRunKeepsLeaseAndIsNotTakenOver() throws Exception {
        postRun("/api/v1/var/runs", "{\"key\":\"lease-first\",\"mode\":\"block\"}").andExpect(status().isAccepted());
        assertThat(varHandler.entered("lease-first", 1).await(2, TimeUnit.SECONDS)).isTrue();
        var queued = postRun("/api/v1/var/runs", "{\"key\":\"lease-queued\",\"mode\":\"block\"}")
                .andExpect(status().isAccepted()).andReturn().getResponse();
        String location = queued.getHeader("Location");
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var heartbeat = jdbc.queryForObject("SELECT heartbeat_at FROM run WHERE kind='var' AND canonical_input::text LIKE '%lease-queued%'", java.sql.Timestamp.class);
            assertThat(heartbeat).isAfter(java.sql.Timestamp.from(Instant.now().minusSeconds(2)));
        });
        mvc.perform(post("/api/v1/var/runs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"key\":\"lease-queued\",\"mode\":\"block\"}")).andExpect(status().isAccepted());
        mvc.perform(get(location)).andExpect(jsonPath("$.attempt.value").value(1))
                .andExpect(jsonPath("$.attempt.unit").value("count")).andExpect(jsonPath("$.queued").value(true));
        varHandler.releaseAll(); varHandler.release("lease-queued");
    }

    @Test @Order(7)
    void queueWaitLimitFailsWithoutExecutionTimestamp() throws Exception {
        postRun("/api/v1/var/runs", "{\"key\":\"queue-blocker\",\"mode\":\"block\"}").andExpect(status().isAccepted());
        assertThat(varHandler.entered("queue-blocker", 1).await(2, TimeUnit.SECONDS)).isTrue();
        var queued = postRun("/api/v1/var/runs", "{\"key\":\"queue-expire\",\"mode\":\"success\"}")
                .andExpect(status().isAccepted()).andReturn().getResponse();
        String location = queued.getHeader("Location");
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() -> mvc.perform(get(location))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.problem.type").value("urn:crl:problem:queue-timeout"))
                .andExpect(jsonPath("$.execStartedAt").value(org.hamcrest.Matchers.nullValue())));
        varHandler.releaseAll();
    }

    @Test @Order(8)
    void queuedRunGetsFullRuntimeStartingAtExecution() throws Exception {
        postRun("/api/v1/var/runs", "{\"key\":\"runtime-blocker\",\"mode\":\"sleep\",\"sleepMs\":1600}")
                .andExpect(status().isAccepted());
        postRun("/api/v1/var/runs", "{\"key\":\"runtime-queued\",\"mode\":\"sleep\",\"sleepMs\":11000}")
                .andExpect(status().isAccepted());
        String id = jdbc.queryForObject("SELECT run_id FROM run WHERE canonical_input::text LIKE '%runtime-queued%'", String.class);
        await().atMost(Duration.ofSeconds(14)).pollInterval(Duration.ofMillis(50)).untilAsserted(() -> {
            var row = jdbc.queryForMap("SELECT status, started_at, exec_started_at, finished_at FROM run WHERE run_id=?", id);
            assertThat(row.get("status")).isEqualTo("SUCCEEDED");
            assertThat(((java.sql.Timestamp) row.get("exec_started_at")).toInstant())
                    .isAfter(((java.sql.Timestamp) row.get("started_at")).toInstant());
            assertThat(((java.sql.Timestamp) row.get("finished_at")).toInstant())
                    .isAfter(((java.sql.Timestamp) row.get("exec_started_at")).toInstant().plusSeconds(9));
        });
    }

    @Test @Order(11)
    void heartbeatPreventsTakeoverDuringTenSecondRun() throws Exception {
        String body = "{\"key\":\"long-live\",\"mode\":\"sleep\",\"sleepMs\":10000}";
        var submitted = postRun("/api/v1/var/runs", body).andExpect(status().isAccepted()).andReturn().getResponse();
        String location = submitted.getHeader("Location");
        await().atMost(Duration.ofSeconds(2)).until(() -> jdbc.queryForObject(
                "SELECT exec_started_at IS NOT NULL FROM run WHERE canonical_input::text LIKE '%long-live%'", Boolean.class));
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(4)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("SELECT status FROM run WHERE canonical_input::text LIKE '%long-live%'", String.class)).isEqualTo("RUNNING"));
        mvc.perform(post("/api/v1/var/runs").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted());
        mvc.perform(get(location)).andExpect(jsonPath("$.attempt.value").value(1))
                .andExpect(jsonPath("$.attempt.unit").value("count"));
        await().atMost(Duration.ofSeconds(12)).pollInterval(Duration.ofMillis(50)).untilAsserted(() ->
                mvc.perform(get(location)).andExpect(jsonPath("$.status").value("SUCCEEDED")));
    }

    @Test @Order(12)
    void runtimeLimitProducesStoredFailure() throws Exception {
        var response = postRun("/api/v1/var/runs", "{\"key\":\"runtime-expire\",\"mode\":\"sleep\",\"sleepMs\":20000}")
                .andExpect(status().isAccepted()).andReturn().getResponse();
        await().atMost(Duration.ofSeconds(14)).pollInterval(Duration.ofMillis(50)).untilAsserted(() ->
                mvc.perform(get(response.getHeader("Location"))).andExpect(jsonPath("$.status").value("FAILED"))
                        .andExpect(jsonPath("$.problem.type").value("urn:crl:problem:run-timeout")));
    }

    @Test @Order(13)
    void retryDoesNothingForSucceededOrRunningRunAndRetriesFailedAttempt() throws Exception {
        String success = "{\"key\":\"retry-success\",\"mode\":\"success\"}";
        var successful = postRun("/api/v1/var/runs", success).andReturn().getResponse();
        String successLocation = successful.getHeader("Location");
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> mvc.perform(get(successLocation))
                .andExpect(jsonPath("$.status").value("SUCCEEDED")));
        postRun("/api/v1/var/runs?retry=true", success).andExpect(status().isOk())
                .andExpect(jsonPath("$.attempt.value").value(1)).andExpect(jsonPath("$.attempt.unit").value("count"));
        assertThat(varHandler.calls("retry-success")).isEqualTo(1);

        String running = "{\"key\":\"retry-running\",\"mode\":\"block\"}";
        postRun("/api/v1/var/runs", running).andExpect(status().isAccepted());
        assertThat(varHandler.entered("retry-running", 1).await(2, TimeUnit.SECONDS)).isTrue();
        postRun("/api/v1/var/runs?retry=true", running).andExpect(status().isAccepted());
        assertThat(varHandler.calls("retry-running")).isEqualTo(1);
        varHandler.release("retry-running");

        String failed = "{\"key\":\"retry-failed\",\"mode\":\"throw-first\"}";
        var failedResp = postRun("/api/v1/var/runs", failed).andExpect(status().isAccepted()).andReturn().getResponse();
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> mvc.perform(get(failedResp.getHeader("Location")))
                .andExpect(jsonPath("$.status").value("FAILED")));
        postRun("/api/v1/var/runs", failed).andExpect(status().isOk())
                .andExpect(jsonPath("$.problem.type").value("urn:crl:problem:run-failed"));
        postRun("/api/v1/var/runs?retry=true", failed).andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> mvc.perform(get(failedResp.getHeader("Location")))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.attempt.value").value(2)).andExpect(jsonPath("$.attempt.unit").value("count")));
    }

    @Test @Order(14)
    void curvePostIsIdempotentAndForgedCanonicalRowReturns409() throws Exception {
        String body = curveBody(50, 70, 90, 100, 110);
        var first = mvc.perform(post("/api/v1/curves").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String id = jsonField(first.getContentAsString(), "curveId");
        var second = mvc.perform(post("/api/v1/curves").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(jsonField(second.getContentAsString(), "curveId")).isEqualTo(id);
        jdbc.update("UPDATE cds_curve SET canonical_input='{\"forged\":true}'::jsonb WHERE curve_id=?", id);
        mvc.perform(post("/api/v1/curves").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:crl:problem:hash-collision"));
    }

    @Test @Order(15)
    void curveCacheMissReadsPostgresThenSecondGetIsHitAndUnknownIs404() throws Exception {
        String body = curveBody(50, 70, 90, 100, 110);
        var created = mvc.perform(post("/api/v1/curves").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String id = jsonField(created.getContentAsString(), "curveId");
        redisConnectionFactory.getConnection().serverCommands().flushDb();
        double misses = meters.counter("crl.curve.cache", "outcome", "miss").count();
        double hits = meters.counter("crl.curve.cache", "outcome", "hit").count();
        mvc.perform(get("/api/v1/curves/{id}", id)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/curves/{id}", id)).andExpect(status().isOk());
        assertThat(meters.counter("crl.curve.cache", "outcome", "miss").count()).isGreaterThan(misses);
        assertThat(meters.counter("crl.curve.cache", "outcome", "hit").count()).isGreaterThan(hits);
        mvc.perform(get("/api/v1/curves/{id}", "0".repeat(64))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:crl:problem:not-found"));
    }

    @Test @Order(16)
    void c6QuotesMapTo422WithTenorAndLowSide() throws Exception {
        mvc.perform(post("/api/v1/curves").contentType(MediaType.APPLICATION_JSON)
                .content("{\"asOf\":\"2026-12-04\",\"quotes\":[{\"tenorYears\":1,\"spreadBp\":100},{\"tenorYears\":3,\"spreadBp\":20}]}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type").value("urn:crl:problem:hazard-out-of-range"))
                .andExpect(jsonPath("$.tenor").value(3.0))
                .andExpect(jsonPath("$.side").value("LOW"));
    }

    @Test @Order(17)
    void cdsRiskUsesStoredCurveAndMatchesC4Fixture() throws Exception {
        var created = mvc.perform(post("/api/v1/curves").contentType(MediaType.APPLICATION_JSON)
                .content(curveBody(50, 70, 90, 100, 110))).andExpect(status().isCreated()).andReturn().getResponse();
        String id = jsonField(created.getContentAsString(), "curveId");
        String risk = "{\"curveId\":\"" + id + "\",\"positions\":[{\"positionId\":\"C4\",\"side\":\"BUYER\",\"notional\":10000000,\"couponBp\":100,\"tenorYears\":5}]}";
        var response = mvc.perform(post("/api/v1/risk/cds").contentType(MediaType.APPLICATION_JSON).content(risk))
                .andExpect(status().isOk()).andReturn().getResponse();
        var position = tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.getContentAsString()).path("positions").get(0);
        assertRelative(fixture("v"), position.path("mtm").path("value").asDouble());
        assertRelative(fixture("cs01"), position.path("cs01Parallel").path("value").asDouble());
        assertThat(position.path("mtm").path("unit").asText()).isEqualTo("USD");
        assertThat(position.path("cs01Parallel").path("unit").asText()).isEqualTo("USD/bp");
        assertThat(position.path("positionId").asText()).isEqualTo("C4");
    }

    @Test @Order(18)
    void cdsRiskRejectsMaturityBeyondLastCurveTenorAs400() throws Exception {
        var created = mvc.perform(post("/api/v1/curves").contentType(MediaType.APPLICATION_JSON)
                .content(curveBody(50, 70, 90))).andExpect(status().isCreated()).andReturn().getResponse();
        String id = jsonField(created.getContentAsString(), "curveId");
        String risk = "{\"curveId\":\"" + id + "\",\"positions\":[{\"positionId\":\"LONG\",\"side\":\"BUYER\",\"notional\":10000000,\"couponBp\":100,\"tenorYears\":7.25}]}";
        mvc.perform(post("/api/v1/risk/cds").contentType(MediaType.APPLICATION_JSON).content(risk))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.type").value("urn:crl:problem:validation"));
    }

    @Test @Order(19)
    void bitemporalCorrectionPreservesOldAndNewKnowledgeAndRejectsOverlap() {
        jdbc.update("INSERT INTO issuer (issuer_id,name,country_code) VALUES ('ISS-TEMP','Temporal issuer','US')");
        jdbc.update("""
                INSERT INTO security (security_id,issuer_id,name,rating,sector,valid_from,valid_to,recorded_from,recorded_to)
                VALUES ('SEC-TEMP','ISS-TEMP','Temporal security','A','Industrials','2026-12-01','infinity',
                        '2026-12-01T00:00:00Z','infinity')
                """);
        securities.replaceTimeline("SEC-TEMP", List.of(new SecurityTimelineEntry("ISS-TEMP", "Temporal security",
                "BBB", "Industrials", java.time.LocalDate.parse("2026-12-01"), null)));
        List<SecurityVersion> old = securities.asOf("SEC-TEMP", java.time.LocalDate.parse("2026-12-05"), Instant.parse("2026-12-09T00:00:00Z"));
        List<SecurityVersion> corrected = securities.asOf("SEC-TEMP", java.time.LocalDate.parse("2026-12-05"), Instant.parse("2026-12-11T00:00:00Z"));
        assertThat(old).extracting(SecurityVersion::rating).containsExactly("A");
        assertThat(corrected).extracting(SecurityVersion::rating).containsExactly("BBB");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO security (security_id,issuer_id,name,rating,sector,valid_from,valid_to,recorded_from,recorded_to)
                VALUES ('SEC-TEMP','ISS-TEMP','Overlap','CCC','Industrials','2026-12-01','infinity',
                        '2026-12-09T00:00:00Z','infinity')
                """)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test @Order(20)
    void springdocListsRunStatusCurvesAndRiskRoutes() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/runs/{runId}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/v1/curves'].post").exists())
                .andExpect(jsonPath("$.paths['/api/v1/risk/cds'].post").exists())
                .andExpect(jsonPath("$.components.schemas.RunResult.properties.unit").exists())
                .andExpect(jsonPath("$.components.schemas.UnitValue.properties.unit").exists())
                .andExpect(jsonPath("$.components.schemas.UnitValues.properties.unit").exists());
    }

    @Test @Order(22)
    void rejectedExecutorSubmissionFinalizesRowAndReturns503() throws Exception {
        ((ThreadPoolExecutor) ReflectionTestUtils.getField(runService, "executor")).shutdown();
        postRun("/api/v1/var/runs", "{\"key\":\"submit-rejected\",\"mode\":\"success\"}")
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("Retry-After", "30"))
                .andExpect(jsonPath("$.type").value("urn:crl:problem:submit-rejected"));
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            assertThat(jdbc.queryForObject("SELECT status FROM run", String.class)).isEqualTo("FAILED");
            assertThat(jdbc.queryForObject("SELECT error->>'type' FROM run", String.class)).isEqualTo("urn:crl:problem:submit-rejected");
        });
    }

    private org.springframework.test.web.servlet.ResultActions postRun(String path, String json) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json));
    }
    private String jsonField(String body, String field) throws Exception {
        return tools.jackson.databind.json.JsonMapper.builder().build().readTree(body).path(field).asText();
    }
    private String curveBody(int... spreads) {
        int[] tenors = {1, 3, 5, 7, 10};
        StringBuilder quotes = new StringBuilder();
        for (int i = 0; i < spreads.length; i++) {
            if (i > 0) quotes.append(',');
            quotes.append("{\"tenorYears\":").append(tenors[i]).append(",\"spreadBp\":").append(spreads[i]).append('}');
        }
        return "{\"asOf\":\"2026-12-04\",\"quotes\":[" + quotes + "]}";
    }
    private double fixture(String quantity) throws Exception {
        try (var stream = getClass().getResourceAsStream("/k1_expected.csv")) {
            assertThat(stream).isNotNull();
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] cells = line.split(",", -1);
                    if (cells.length >= 5 && cells[0].equals("C4") && cells[1].equals(quantity)) return Double.parseDouble(cells[3]);
                }
            }
        }
        throw new AssertionError("C4 " + quantity + " fixture not found");
    }
    private String canonicalRunInput(String kind, String request) throws Exception {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var root = mapper.createObjectNode();
        root.put("kind", kind); root.put("modelVersion", "credit-risk-lab-v0.2");
        root.set("request", mapper.readTree(request));
        return mapper.writeValueAsString(root);
    }
    private String sha256(String input) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    private void assertRelative(double expected, double actual) {
        assertThat(actual).isCloseTo(expected, org.assertj.core.data.Offset.offset(Math.abs(expected) * 1e-6));
    }
}
