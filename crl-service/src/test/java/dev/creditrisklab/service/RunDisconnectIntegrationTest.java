package dev.creditrisklab.service;

import dev.creditrisklab.service.runs.ControlledRunHandler;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = CreditRiskLabApplication.class)
@Testcontainers
@Import({FakeRunHandlerConfiguration.class, RunDisconnectIntegrationTest.FixedClockConfig.class})
class RunDisconnectIntegrationTest {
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

    @Value("${local.server.port}") int serverPort;
    @Autowired JdbcTemplate jdbc;
    @Autowired @Qualifier("varRunHandler") ControlledRunHandler varHandler;
    @Autowired RedisConnectionFactory redisConnectionFactory;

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

    @Test
    void clientDisconnectRightAfter202StillCompletesRun() throws Exception {
        String body = "{\"key\":\"client-disconnect\",\"mode\":\"block\"}";
        String location = sendPostThenDisconnect(body);
        assertThat(varHandler.entered("client-disconnect", 1).await(2, TimeUnit.SECONDS)).isTrue();
        varHandler.release("client-disconnect");

        HttpClient client = HttpClient.newHttpClient();
        URI statusUri = URI.create("http://127.0.0.1:" + serverPort + location);
        AtomicReference<HttpResponse<String>> response = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(6)).pollInterval(Duration.ofMillis(100)).until(() -> {
            HttpResponse<String> current = client.send(HttpRequest.newBuilder(statusUri).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            response.set(current);
            return current.statusCode() == 200
                    && JsonMapper.builder().build().readTree(current.body()).path("status").asText().equals("SUCCEEDED");
        });

        var completed = JsonMapper.builder().build().readTree(response.get().body());
        assertThat(completed.path("results").isArray()).isTrue();
        assertThat(completed.path("results").size()).isEqualTo(1);
        assertThat(varHandler.calls("client-disconnect")).isEqualTo(1);
    }

    private String sendPostThenDisconnect(String body) throws Exception {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), serverPort)) {
            socket.setSoTimeout(5_000);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
            writer.write("POST /api/v1/var/runs HTTP/1.1\r\n");
            writer.write("Host: 127.0.0.1:" + serverPort + "\r\n");
            writer.write("Content-Type: application/json\r\n");
            writer.write("Content-Length: " + bodyBytes.length + "\r\n");
            writer.write("Connection: close\r\n\r\n");
            writer.flush();
            socket.getOutputStream().write(bodyBytes);
            socket.getOutputStream().flush();

            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            String statusLine = reader.readLine();
            assertThat(statusLine).contains(" 202 ");
            String location = null;
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                if (header.regionMatches(true, 0, "Location:", 0, "Location:".length())) {
                    location = header.substring("Location:".length()).trim();
                    break;
                }
            }
            assertThat(location).startsWith("/api/v1/runs/");
            return location;
        }
    }
}
