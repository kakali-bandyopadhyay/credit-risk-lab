package dev.creditrisklab.service.runs;

import dev.creditrisklab.service.CreditRiskLabApplication;
import dev.creditrisklab.service.FakeRunHandlerConfiguration;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = CreditRiskLabApplication.class)
@AutoConfigureMockMvc
@Testcontainers
@Import({FakeRunHandlerConfiguration.class, RunTakeoverIntegrationTest.FixedClockConfig.class})
@TestMethodOrder(OrderAnnotation.class)
class RunTakeoverIntegrationTest {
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
        // A real crash frees its worker; the second worker stands in for the new process.
        properties.add("crl.runs.workers", () -> 2);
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
    @Autowired RedisConnectionFactory redisConnectionFactory;
    @Autowired RunService runService;

    @BeforeEach void clean() {
        varHandler.reset();
        jdbc.execute("TRUNCATE risk_result, run, cds_curve, position, cds_quote, spread_history, clo_loan, security, issuer");
        redisConnectionFactory.getConnection().serverCommands().flushDb();
    }

    @AfterEach void releaseHandlers() {
        varHandler.releaseAll();
        await().atMost(Duration.ofSeconds(4)).pollInterval(Duration.ofMillis(50))
                .until(() -> jdbc.queryForObject("SELECT count(*) FROM run WHERE status='RUNNING'", Integer.class) == 0);
    }

    @Test @Order(1)
    void crashedRunCanBeTakenOverAndAttemptIncrements() throws Exception {
        int fencedBefore = runService.fencedHeartbeatUpdateCount();
        String body = "{\"key\":\"takeover\",\"mode\":\"ignore-cancel-success\"}";
        postRun(body).andExpect(status().isAccepted());
        assertThat(varHandler.entered("takeover", 1).await(2, TimeUnit.SECONDS)).isTrue();
        String id = jdbc.queryForObject("SELECT run_id FROM run WHERE canonical_input::text LIKE '%takeover%'", String.class);
        jdbc.update("UPDATE run SET heartbeat_at=now()-interval '5 seconds' WHERE run_id=?", id);
        postRun(body).andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(4)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("SELECT status FROM run WHERE run_id=?", String.class, id)).isEqualTo("SUCCEEDED"));
        assertThat(jdbc.queryForObject("SELECT attempt FROM run WHERE run_id=?", Integer.class, id)).isEqualTo(2);
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
                assertThat(runService.fencedHeartbeatUpdateCount()).isEqualTo(fencedBefore + 1));
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() ->
                assertThat(runService.heartbeatTaskCancelled(id, 1)).isTrue());
        varHandler.release("takeover");
        await().atMost(Duration.ofSeconds(2)).until(() -> varHandler.calls("takeover") == 2);
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM risk_result WHERE run_id=? AND attempt=1", Integer.class, id)).isZero();
            assertThat(jdbc.queryForObject("SELECT value FROM risk_result WHERE run_id=? AND attempt=2", Double.class, id)).isEqualTo(2.0);
        });
    }

    @Test @Order(2)
    void fencedOldSuccessAndFailureCannotOverwriteNewAttempt() throws Exception {
        for (String key : List.of("fence-success", "fence-failure")) {
            String mode = key.endsWith("success") ? "ignore-cancel-success" : "ignore-cancel-fail";
            String body = "{\"key\":\"" + key + "\",\"mode\":\"" + mode + "\"}";
            postRun(body).andExpect(status().isAccepted());
            assertThat(varHandler.entered(key, 1).await(2, TimeUnit.SECONDS)).isTrue();
            String id = jdbc.queryForObject("SELECT run_id FROM run WHERE canonical_input::text LIKE ?", String.class, "%" + key + "%");
            jdbc.update("UPDATE run SET heartbeat_at=now()-interval '5 seconds' WHERE run_id=?", id);
            postRun(body).andExpect(status().isAccepted());
            await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT status FROM run WHERE run_id=?", String.class, id)).isEqualTo("SUCCEEDED"));
            varHandler.release(key);
            await().atMost(Duration.ofSeconds(2)).until(() -> varHandler.calls(key) == 2);
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(jdbc.queryForObject("SELECT attempt FROM run WHERE run_id=?", Integer.class, id)).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT value FROM risk_result WHERE run_id=? AND attempt=2", Double.class, id)).isEqualTo(2.0);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM risk_result WHERE run_id=? AND attempt=1", Integer.class, id)).isZero();
                assertThat(jdbc.queryForObject("SELECT error IS NULL FROM run WHERE run_id=?", Boolean.class, id)).isTrue();
            });
        }
    }

    @Test @Order(3)
    void runningRowLeftByCrashImmediatelyAfterInsertIsTakenOverOnDuplicatePost() throws Exception {
        String body = "{\"key\":\"crash-after-insert\",\"mode\":\"success\"}";
        String canonical = canonicalRunInput("var", body);
        String id = sha256(canonical);
        jdbc.update("""
                INSERT INTO run (run_id,kind,canonical_input,model_version,status,attempt,started_at,heartbeat_at)
                VALUES (?, 'var', CAST(? AS jsonb), 'credit-risk-lab-v0.2', 'RUNNING', 1,
                        now()-interval '5 minutes', now()-interval '5 seconds')
                """, id, canonical);
        postRun(body).andExpect(status().isAccepted()).andExpect(jsonPath("$.runId").value(id));
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertThat(jdbc.queryForObject("SELECT status FROM run WHERE run_id=?", String.class, id)).isEqualTo("SUCCEEDED");
            assertThat(jdbc.queryForObject("SELECT attempt FROM run WHERE run_id=?", Integer.class, id)).isEqualTo(2);
        });
    }

    private org.springframework.test.web.servlet.ResultActions postRun(String body) throws Exception {
        return mvc.perform(post("/api/v1/var/runs").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String canonicalRunInput(String kind, String request) throws Exception {
        var mapper = JsonMapper.builder().build();
        var root = mapper.createObjectNode();
        root.put("kind", kind);
        root.put("modelVersion", "credit-risk-lab-v0.2");
        root.set("request", mapper.readTree(request));
        return mapper.writeValueAsString(root);
    }

    private String sha256(String input) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
