package dev.creditrisklab.service.limits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.creditrisklab.service.config.BookCurrency;
import dev.creditrisklab.service.runs.MeasureUnits;
import dev.creditrisklab.service.runs.LimitsService;
import dev.creditrisklab.service.runs.RunService;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** API and persistence tests for the contract s4.2 limits, proposal, and audit routes. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class LimitsApiIntegrationTest {
    private static final LocalDate AS_OF = LocalDate.parse("2026-12-03");
    private static final String BOOK = "TEST";
    private static final String AGENT = "test-agent-token";
    private static final String APPROVER = "test-approver-token";
    private static final String HASH = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("credit_risk_lab")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("CRL_AGENT_TOKEN", () -> AGENT);
        registry.add("CRL_APPROVER_TOKEN", () -> APPROVER);
        registry.add("crl.limits.file", () -> "classpath:limits/test-limits.yaml");
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired RunService runs;
    @Autowired JsonMapper json;

    private String runId;

    @BeforeEach
    void seedBookAndSuccessfulVarRun() throws Exception {
        jdbc.sql("TRUNCATE TABLE agent_audit, proposal, risk_result, run, position, cds_quote, "
                + "spread_history, security, issuer CASCADE").update();
        jdbc.sql("INSERT INTO issuer(issuer_id, name, country_code) VALUES ('TEST-ISS', 'Test issuer', 'US')").update();
        insertSecurity("IG-SEC", "IG security", "BBB");
        insertSecurity("HY-SEC", "HY security", "B");
        insertPosition("IG-POS", "IG-SEC", "BUYER");
        insertPosition("HY-POS", "HY-SEC", "SELLER");
        for (String securityId : List.of("IG-SEC", "HY-SEC")) {
            for (int tenor : List.of(1, 3, 5, 7, 10)) {
                jdbc.sql("INSERT INTO cds_quote(security_id, tenor_years, spread_bp, as_of) "
                        + "VALUES (:security, :tenor, :spread, :asOf)")
                        .param("security", securityId)
                        .param("tenor", tenor)
                        .param("spread", 50 + tenor * 5)
                        .param("asOf", AS_OF)
                        .update();
            }
        }
        var request = json.createObjectNode();
        request.put("asOf", AS_OF.toString());
        request.put("book", BOOK);
        runId = runs.canonicalRunId("var", request);
        jdbc.sql("""
                INSERT INTO run (run_id, kind, canonical_input, model_version, status, attempt, started_at, heartbeat_at, finished_at)
                VALUES (:id, 'var', CAST(:input AS jsonb), 'test', 'SUCCEEDED', 1, now(), now(), now())
                """)
                .param("id", runId)
                .param("input", request.toString())
                .update();
        insertResult("VAR_99", 101, "ALL");
        insertResult("ES_975", 201, "ALL");
        insertResult("VAR_CONTRIBUTION", 60, "AA");
        insertResult("VAR_CONTRIBUTION", 41, "BBB");
        insertResult("VAR_CONTRIBUTION", 0, "B");
    }

    @Test
    void limitCheckReturnsHandCheckedGroupsNamesAndStrictBreachRows() throws Exception {
        mvc.perform(get("/api/v1/limits").param("asOf", AS_OF.toString()).param("book", "UNKNOWN"))
                .andExpect(status().isNotFound());
        JsonNode response = check();
        assertThat(response.path("varRunId").asString()).isEqualTo(runId);
        List<JsonNode> rows = iterable(response.path("checks"));
        assertThat(rows).hasSize(6);
        assertThat(find(rows, "VAR_99", "BOOK").path("status").asString()).isEqualTo("BREACH");
        assertThat(find(rows, "ES_975", "BOOK").path("status").asString()).isEqualTo("BREACH");
        assertThat(find(rows, "IG_CS01", "IG").path("value").path("unit").asString()).isEqualTo("USD/bp");
        JsonNode hy = find(rows, "HY_CS01", "HY");
        assertThat(hy.path("value").path("value").asDouble()).isNegative();
        assertThat(hy.path("status").asString()).isEqualTo("BREACH");
        assertThat(hy.path("excess").path("value").asDouble()).isPositive();
        assertThat(find(rows, "JTD_SINGLE_NAME", "HY-SEC").path("securityName").asString()).isEqualTo("HY security");
        assertThat(response.path("breaches").size()).isEqualTo(5);
        assertThat(find(rows, "JTD_SINGLE_NAME", "HY-SEC").path("status").asString()).isEqualTo("BREACH");
        assertThat(find(rows, "JTD_SINGLE_NAME", "IG-SEC").path("status").asString()).isEqualTo("OK");
        assertThat(find(rows, "IG_CS01", "IG").path("value").path("value").asDouble()).isPositive();
    }

    @Test
    void breachIdIsStableAndChangesWithLimitsVersion() throws Exception {
        String firstId = hyBreachId();
        assertThat(firstId).isEqualTo(hyBreachId());
        LimitsService secondVersionService = limitsServiceForVersion("test-limits-v2");
        String secondId = secondVersionService.checkResponse(AS_OF, BOOK).breaches().stream()
                .filter(row -> "HY_CS01".equals(row.get("measure")))
                .map(row -> (String) row.get("breachId"))
                .findFirst().orElseThrow();
        assertThat(secondId).isNotEqualTo(firstId);
    }

    @Test
    void valuesEqualToTheirLimitsAreNotBreaches() throws Exception {
        jdbc.sql("UPDATE risk_result SET value = CASE measure WHEN 'VAR_99' THEN 100 WHEN 'ES_975' THEN 200 END "
                + "WHERE run_id = :id AND measure IN ('VAR_99', 'ES_975')").param("id", runId).update();
        JsonNode response = check();
        assertThat(find(iterable(response.path("checks")), "VAR_99", "BOOK").path("status").asString()).isEqualTo("OK");
        assertThat(find(iterable(response.path("checks")), "ES_975", "BOOK").path("status").asString()).isEqualTo("OK");
        assertThat(find(iterable(response.path("checks")), "VAR_99", "BOOK").has("excess")).isFalse();
    }

    @Test
    void missingAndRunningVarRunsReturnConflictWithCanonicalRunId() throws Exception {
        jdbc.sql("DELETE FROM risk_result WHERE run_id = :id").param("id", runId).update();
        jdbc.sql("DELETE FROM run WHERE run_id = :id").param("id", runId).update();
        JsonNode missing = error(mvc.perform(get("/api/v1/limits/check").param("asOf", AS_OF.toString()).param("book", BOOK))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString());
        assertThat(missing.path("runId").asString()).isEqualTo(runId);
        assertThat(missing.path("status").asString()).isEqualTo("MISSING");
        assertThat(missing.path("hint").asString()).contains("POST /api/v1/var/runs");
        jdbc.sql("""
                INSERT INTO run (run_id, kind, canonical_input, model_version, status, attempt, started_at, heartbeat_at)
                VALUES (:id, 'var', '{}'::jsonb, 'test', 'RUNNING', 1, now(), now())
                """).param("id", runId).update();
        JsonNode running = error(mvc.perform(get("/api/v1/limits/check").param("asOf", AS_OF.toString()).param("book", BOOK))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString());
        assertThat(running.path("runId").asString()).isEqualTo(runId);
        assertThat(running.path("status").asString()).isEqualTo("RUNNING");
    }

    @Test
    void contributionsRankVarAndReturnEsUnavailableAndUnknownNotFound() throws Exception {
        JsonNode check = check();
        String varId = find(iterable(check.path("breaches")), "VAR_99", "BOOK").path("breachId").asString();
        JsonNode varDrivers = json.readTree(mvc.perform(get("/api/v1/limits/contributions")
                .param("asOf", AS_OF.toString()).param("book", BOOK).param("breachId", varId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        double sum = iterable(varDrivers.path("drivers")).stream()
                .mapToDouble(row -> row.path("contribution").path("value").asDouble()).sum();
        assertThat(sum).isCloseTo(101, org.assertj.core.data.Offset.offset(Math.abs(101) * 1e-7));
        assertThat(varDrivers.path("drivers").get(0).path("driver").asString()).isEqualTo("AA");

        String esId = find(iterable(check.path("breaches")), "ES_975", "BOOK").path("breachId").asString();
        JsonNode es = json.readTree(mvc.perform(get("/api/v1/limits/contributions")
                .param("asOf", AS_OF.toString()).param("book", BOOK).param("breachId", esId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(es.path("available").asBoolean()).isFalse();
        assertThat(es.path("reason").asString()).isEqualTo("ES contribution not computed in v0.1");
        mvc.perform(get("/api/v1/limits/contributions").param("asOf", AS_OF.toString())
                .param("book", BOOK).param("breachId", "br_missing"))
                .andExpect(status().isNotFound());
    }

    @Test
    void bookSummaryMatchesPositionAndNotionalTotals() throws Exception {
        JsonNode response = json.readTree(mvc.perform(get("/api/v1/book/summary")
                .param("asOf", AS_OF.toString()).param("book", BOOK))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(response.path("positions").path("value").asInt()).isEqualTo(2);
        assertThat(response.path("gross_notional").path("value").asDouble()).isEqualTo(20_000_000);
        assertThat(response.path("net_cs01").path("value").asDouble())
                .isEqualTo(response.path("ig_cs01").path("value").asDouble()
                        + response.path("hy_cs01").path("value").asDouble());
    }

    @Test
    void proposalsReturnCreatedThenExistingAndRejectInvalidBodies() throws Exception {
        String breachId = hyBreachId();
        String payload = proposalBody(breachId, "BUY_PROTECTION", false);
        JsonNode first = json.readTree(mvc.perform(post("/api/v1/proposals").header("X-CRL-Token", AGENT)
                .contentType("application/json").content(payload)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
        JsonNode repeat = json.readTree(mvc.perform(post("/api/v1/proposals").header("X-CRL-Token", AGENT)
                .contentType("application/json").content(proposalBody(breachId, "NO_ACTION", false)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(repeat.path("proposalId").asString()).isEqualTo(first.path("proposalId").asString());

        mvc.perform(post("/api/v1/proposals").header("X-CRL-Token", AGENT).contentType("application/json")
                .content(proposalBody("br_not_current", "BUY_PROTECTION", false)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/v1/proposals").header("X-CRL-Token", AGENT).contentType("application/json")
                .content(proposalBody(breachId, "NOPE", false)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/proposals").header("X-CRL-Token", AGENT).contentType("application/json")
                .content(proposalBody(breachId, "BUY_PROTECTION", true)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void concurrentSameBreachProposalCreatesOneRowAndReturnsOneId() throws Exception {
        String breachId = hyBreachId();
        String payload = proposalBody(breachId, "BUY_PROTECTION", false);
        CompletableFuture<String> left = CompletableFuture.supplyAsync(() -> postProposal(payload));
        CompletableFuture<String> right = CompletableFuture.supplyAsync(() -> postProposal(payload));
        JsonNode a = json.readTree(left.get(30, TimeUnit.SECONDS));
        JsonNode b = json.readTree(right.get(30, TimeUnit.SECONDS));
        assertThat(a.path("proposalId").asString()).isEqualTo(b.path("proposalId").asString());
        assertThat(jdbc.sql("SELECT count(*) FROM proposal WHERE breach_id = :id").param("id", breachId)
                .query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void authRolesAndOneWayApprovalTransitionsAreEnforced() throws Exception {
        String response = postProposal(proposalBody(hyBreachId(), "BUY_PROTECTION", false));
        JsonNode created = json.readTree(response);
        String id = created.path("proposalId").asString();
        String decision = "{\"decidedBy\":\"reviewer\"}";
        mvc.perform(post("/api/v1/proposals/{id}/approve", id).contentType("application/json").content(decision))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/proposals/{id}/reject", id).header("X-CRL-Token", AGENT)
                .contentType("application/json").content(decision)).andExpect(status().isForbidden());
        JsonNode approved = json.readTree(mvc.perform(post("/api/v1/proposals/{id}/approve", id)
                .header("X-CRL-Token", APPROVER).contentType("application/json").content(decision))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(approved.path("status").asString()).isEqualTo("APPROVED");
        assertThat(approved.path("decidedBy").asString()).isEqualTo("reviewer");
        assertThat(approved.path("decidedAt").isTextual()).isTrue();
        mvc.perform(post("/api/v1/proposals/{id}/approve", id).header("X-CRL-Token", APPROVER)
                .contentType("application/json").content(decision)).andExpect(status().isConflict());
    }

    @Test
    void auditIsAppendOnlyAndRejectsBadHash() throws Exception {
        String body = auditBody(HASH);
        mvc.perform(post("/api/v1/agent/audit").header("X-CRL-Token", AGENT)
                .contentType("application/json").content(body)).andExpect(status().isCreated());
        long auditId = jdbc.sql("SELECT audit_id FROM agent_audit").query(Long.class).single();
        assertThatThrownBy(() -> jdbc.sql("UPDATE agent_audit SET tool = 'changed' WHERE audit_id = :id")
                .param("id", auditId).update()).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM agent_audit WHERE audit_id = :id")
                .param("id", auditId).update()).isInstanceOf(RuntimeException.class);
        mvc.perform(post("/api/v1/agent/audit").header("X-CRL-Token", AGENT)
                .contentType("application/json").content(auditBody("BAD"))).andExpect(status().isBadRequest());
    }

    @Test
    void numericLimitAndSummaryFieldsUseOnlyClosedUnits() throws Exception {
        assertNumbersHaveUnits(json.readTree(mvc.perform(get("/api/v1/limits").param("asOf", AS_OF.toString())
                .param("book", BOOK)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()));
        JsonNode current = check();
        assertNumbersHaveUnits(current);
        String varBreachId = find(iterable(current.path("breaches")), "VAR_99", "BOOK")
                .path("breachId").asString();
        JsonNode contributions = json.readTree(mvc.perform(get("/api/v1/limits/contributions")
                .param("asOf", AS_OF.toString()).param("book", BOOK).param("breachId", varBreachId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertNumbersHaveUnits(contributions);
        JsonNode summary = json.readTree(mvc.perform(get("/api/v1/book/summary").param("asOf", AS_OF.toString())
                .param("book", BOOK)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertNumbersHaveUnits(summary);
        JsonNode proposals = json.readTree(mvc.perform(get("/api/v1/proposals").param("asOf", AS_OF.toString())
                .param("book", BOOK)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertNumbersHaveUnits(proposals);
        JsonNode audit = json.readTree(mvc.perform(get("/api/v1/agent/audit")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertNumbersHaveUnits(audit);
        assertThat(MeasureUnits.isKnownUnit("USD/bp", new BookCurrency("USD"))).isTrue();
    }

    @Test
    void limitsCatalogRejectsMissingAndNegativeStartupConfiguration() throws Exception {
        var loader = new DefaultResourceLoader();
        var missing = new LimitsCatalog(loader, "classpath:limits/limits-missing.yaml");
        assertThatThrownBy(missing::afterPropertiesSet).isInstanceOf(Exception.class);
        var negative = new LimitsCatalog(loader, "classpath:limits/limits-negative.yaml");
        assertThatThrownBy(negative::afterPropertiesSet).isInstanceOf(IllegalStateException.class);
    }

    private JsonNode check() throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/limits/check")
                .param("asOf", AS_OF.toString()).param("book", BOOK))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private String hyBreachId() throws Exception {
        return find(iterable(check().path("breaches")), "HY_CS01", "HY").path("breachId").asString();
    }

    private String postProposal(String payload) {
        try {
            return mvc.perform(post("/api/v1/proposals").header("X-CRL-Token", AGENT)
                            .contentType("application/json").content(payload))
                    .andReturn().getResponse().getContentAsString();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private String proposalBody(String breachId, String actionType, boolean extraField) {
        String action = actionType.equals("NO_ACTION") ? "{\"type\":\"NO_ACTION\"}"
                : "{\"type\":\"" + actionType + "\",\"target\":\"HY-SEC\",\"notional\":{\"value\":1000,\"unit\":\"USD\"},\"tenorYears\":5}";
        return "{\"asOf\":\"" + AS_OF + "\",\"book\":\"TEST\",\"breachId\":\"" + breachId
                + "\",\"action\":" + action + ",\"rationale\":\"review\",\"agentRunId\":\"run-1\","
                + "\"model\":\"model-1\",\"promptVersion\":\"p1\"" + (extraField ? ",\"extra\":true" : "") + "}";
    }

    private String auditBody(String argsHash) {
        return "{\"agentRunId\":\"run-1\",\"breachId\":null,\"step\":0,\"tool\":\"get_limits\","
                + "\"argsSha256\":\"" + argsHash + "\",\"responseSha256\":\"" + HASH + "\","
                + "\"model\":\"model-1\",\"promptVersion\":\"p1\",\"inputTokens\":0,"
                + "\"outputTokens\":0,\"latencyMs\":0}";
    }

    private void insertSecurity(String id, String name, String rating) {
        jdbc.sql("INSERT INTO security(security_id, issuer_id, name, rating, sector, valid_from) "
                + "VALUES (:id, 'TEST-ISS', :name, :rating, 'Test', :asOf)")
                .param("id", id).param("name", name).param("rating", rating).param("asOf", AS_OF).update();
    }

    private void insertPosition(String id, String securityId, String side) {
        jdbc.sql("INSERT INTO position(position_id, book, security_id, side, notional, coupon_bp, as_of) "
                + "VALUES (:id, :book, :security, :side, 10000000, 100, :asOf)")
                .param("id", id).param("book", BOOK).param("security", securityId)
                .param("side", side).param("asOf", AS_OF).update();
    }

    private void insertResult(String measure, double value, String bucket) {
        jdbc.sql("INSERT INTO risk_result(run_id, attempt, position_id, measure, bucket, value, unit) "
                + "VALUES (:id, 1, 'BOOK', :measure, :bucket, :value, :unit)")
                .param("id", runId).param("measure", measure).param("bucket", bucket).param("value", value)
                .param("unit", MeasureUnits.unitFor(measure, new BookCurrency("USD"))).update();
    }

    private List<JsonNode> iterable(JsonNode array) {
        var rows = new java.util.ArrayList<JsonNode>();
        array.forEach(rows::add);
        return rows;
    }

    private JsonNode find(List<JsonNode> rows, String measure, String name) {
        return rows.stream().filter(row -> row.path("measure").asString().equals(measure)
                        && row.path("name").asString().equals(name))
                .findFirst().orElseThrow();
    }

    private JsonNode error(String body) throws Exception {
        return json.readTree(body);
    }

    private void assertNumbersHaveUnits(JsonNode node) {
        if (node.isNumber()) {
            throw new AssertionError("numeric value has no {value, unit} wrapper: " + node);
        }
        if (node.isObject()) {
            if (node.has("value") && node.path("value").isNumber()) {
                assertThat(node.path("unit").asString()).isIn("USD", "USD/bp", "bp", "decimal_rate",
                        "annuity_factor", "per_year", "probability", "statistic", "count", "code", "years");
                return; // a valid {value, unit} wrapper – its own number is not a bare value
            }
            node.properties().forEach(entry -> assertNumbersHaveUnits(entry.getValue()));
        } else if (node.isArray()) {
            node.forEach(this::assertNumbersHaveUnits);
        }
    }

    private LimitsService limitsServiceForVersion(String version) throws Exception {
        var file = Files.createTempFile("limits-version-", ".yaml");
        Files.writeString(file, "version: " + version + "\nbooks:\n  TEST:\n    var_limit: 100\n"
                + "    es_limit: 200\n    hy_cs01_limit: 0.1\n    ig_cs01_limit: 0.1\n    jtd_single_name_limit: 1\n");
        LimitsCatalog catalog = new LimitsCatalog(new DefaultResourceLoader(), file.toUri().toString());
        catalog.afterPropertiesSet();
        file.toFile().deleteOnExit();
        return new LimitsService(catalog, runs, jdbc, json, new BookCurrency("USD"));
    }
}
