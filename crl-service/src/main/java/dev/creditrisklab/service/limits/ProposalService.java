package dev.creditrisklab.service.limits;

import static dev.creditrisklab.service.limits.ProposalModels.*;

import dev.creditrisklab.service.runs.LimitsService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Persistence, validation, and token checks for proposal and audit operations. */
@Service
public class ProposalService {
    private static final Set<String> PROPOSAL_FIELDS = Set.of(
            "asOf", "book", "breachId", "action", "rationale", "agentRunId", "model", "promptVersion");
    private static final Set<String> DECISION_FIELDS = Set.of("decidedBy");
    private static final Set<String> AUDIT_FIELDS = Set.of(
            "agentRunId", "breachId", "step", "tool", "argsSha256", "responseSha256",
            "model", "promptVersion", "inputTokens", "outputTokens", "latencyMs");
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final LimitsService limits;
    private final String agentToken;
    private final String approverToken;

    public ProposalService(
            JdbcClient jdbc,
            JsonMapper json,
            LimitsService limits,
            @Value("${CRL_AGENT_TOKEN:}") String agentToken,
            @Value("${CRL_APPROVER_TOKEN:}") String approverToken) {
        this.jdbc = jdbc;
        this.json = json;
        this.limits = limits;
        this.agentToken = agentToken;
        this.approverToken = approverToken;
    }

    public ProposalListResponse list(LocalDate asOf, String book, String status) {
        String selectedStatus = status == null ? "PENDING_APPROVAL" : status;
        List<ProposalResponse> proposals = jdbc.sql("""
                        SELECT proposal_id, breach_id, as_of, book, measure, name, limits_version,
                               action::text, rationale, agent_run_id, model, prompt_version, status,
                               created_at, decided_by, decided_at
                        FROM proposal
                        WHERE as_of = :asOf AND book = :book AND status = :status
                        ORDER BY created_at
                        """)
                .param("asOf", asOf)
                .param("book", book)
                .param("status", selectedStatus)
                .query((rs, row) -> new ProposalResponse(
                        rs.getObject(1).toString(), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), readJson(rs.getString(8)),
                        rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13),
                        rs.getTimestamp(14).toInstant(), rs.getString(15),
                        rs.getTimestamp(16) == null ? null : rs.getTimestamp(16).toInstant()))
                .list();
        long pending = jdbc.sql("SELECT count(*) FROM proposal WHERE as_of = :asOf AND book = :book AND status = 'PENDING_APPROVAL'")
                .param("asOf", asOf)
                .param("book", book)
                .query(Long.class)
                .single();
        return new ProposalListResponse(new Count(pending, "count"), proposals);
    }

    public CreatedProposal create(String token, JsonNode body) {
        requireToken(token, agentToken);
        requireExactFields(body, PROPOSAL_FIELDS, "breachId");
        CreateProposalRequest request = readProposalRequest(body);
        validateAction(request.action());

        LocalDate asOf = LocalDate.parse(request.asOf());
        var current = limits.checkResponse(asOf, request.book());
        java.util.Map<String, Object> breach = current.breaches().stream()
                .filter(row -> request.breachId().equals(row.get("breachId")))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "breach is not current"));

        UUID proposalId = UUID.randomUUID();
        int inserted = jdbc.sql("""
                        INSERT INTO proposal (
                            proposal_id, breach_id, as_of, book, measure, name, limits_version,
                            action, rationale, agent_run_id, model, prompt_version)
                        VALUES (:id, :breachId, :asOf, :book, :measure, :name, :limitsVersion,
                                CAST(:action AS jsonb), :rationale, :agentRunId, :model, :promptVersion)
                        ON CONFLICT (breach_id) DO NOTHING
                        """)
                .param("id", proposalId)
                .param("breachId", request.breachId())
                .param("asOf", asOf)
                .param("book", request.book())
                .param("measure", breach.get("measure"))
                .param("name", breach.get("name"))
                .param("limitsVersion", current.limitsVersion())
                .param("action", request.action().toString())
                .param("rationale", request.rationale())
                .param("agentRunId", request.agentRunId())
                .param("model", request.model())
                .param("promptVersion", request.promptVersion())
                .update();
        CreatedProposalResponse proposal = jdbc.sql("""
                        SELECT proposal_id, breach_id, as_of, book, measure, name, limits_version,
                               action::text, rationale, agent_run_id, model, prompt_version, status
                        FROM proposal WHERE breach_id = :breachId
                        """)
                .param("breachId", request.breachId())
                .query((rs, row) -> new CreatedProposalResponse(
                        rs.getObject(1).toString(), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), readJson(rs.getString(8)),
                        rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13)))
                .single();
        return new CreatedProposal(proposal, inserted == 1);
    }

    public DecisionResponse decide(UUID id, String decision, String token, JsonNode body) {
        if (!Set.of("approve", "reject").contains(decision)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "not found");
        }
        requireToken(token, approverToken);
        requireExactFields(body, DECISION_FIELDS);
        DecisionRequest request = readDecisionRequest(body);
        if (request.decidedBy() == null || request.decidedBy().isBlank()
                || request.decidedBy().length() > 100) {
            throw new IllegalArgumentException("decidedBy must be 1 to 100 characters");
        }
        String newStatus = decision.equals("approve") ? "APPROVED" : "REJECTED";
        int updated = jdbc.sql("""
                        UPDATE proposal
                        SET status = :status, decided_by = :decidedBy, decided_at = now()
                        WHERE proposal_id = :id AND status = 'PENDING_APPROVAL'
                        """)
                .param("status", newStatus)
                .param("decidedBy", request.decidedBy())
                .param("id", id)
                .update();
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "proposal is no longer pending");
        }
        return jdbc.sql("SELECT proposal_id, status, decided_by, decided_at FROM proposal WHERE proposal_id = :id")
                .param("id", id)
                .query((rs, row) -> new DecisionResponse(
                        rs.getObject(1).toString(), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant()))
                .single();
    }

    public AuditCreatedResponse appendAudit(String token, JsonNode body) {
        requireToken(token, agentToken);
        requireExactFields(body, AUDIT_FIELDS, "breachId");
        AuditRequest request = readAuditRequest(body);
        validateAudit(request);
        long id = jdbc.sql("""
                        INSERT INTO agent_audit (
                            agent_run_id, breach_id, step, tool, args_sha256, response_sha256,
                            model, prompt_version, input_tokens, output_tokens, latency_ms)
                        VALUES (:agentRunId, :breachId, :step, :tool, :argsHash, :responseHash,
                                :model, :promptVersion, :inputTokens, :outputTokens, :latencyMs)
                        RETURNING audit_id
                        """)
                .param("agentRunId", request.agentRunId())
                .param("breachId", request.breachId())
                .param("step", request.step())
                .param("tool", request.tool())
                .param("argsHash", request.argsSha256())
                .param("responseHash", request.responseSha256())
                .param("model", request.model())
                .param("promptVersion", request.promptVersion())
                .param("inputTokens", request.inputTokens())
                .param("outputTokens", request.outputTokens())
                .param("latencyMs", request.latencyMs())
                .query(Long.class)
                .single();
        return new AuditCreatedResponse(new Count(id, "count"));
    }

    public List<AuditResponse> listAudit(String breachId) {
        var query = jdbc.sql("""
                SELECT audit_id, agent_run_id, breach_id, step, tool, args_sha256, response_sha256,
                       model, prompt_version, input_tokens, output_tokens, latency_ms, ts
                FROM agent_audit
                """ + (breachId == null ? "" : " WHERE breach_id = :breachId") + " ORDER BY audit_id");
        if (breachId != null) {
            query.param("breachId", breachId);
        }
        return query.query((rs, row) -> new AuditResponse(
                new Count(rs.getLong(1), "count"), rs.getString(2), rs.getString(3),
                new Count(rs.getInt(4), "count"), rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getString(8), rs.getString(9), new Count(rs.getInt(10), "count"),
                new Count(rs.getInt(11), "count"), rs.getLong(12) + " ms", rs.getTimestamp(13).toInstant()))
                .list();
    }

    private CreateProposalRequest readProposalRequest(JsonNode body) {
        return new CreateProposalRequest(requiredString(body, "asOf"), requiredString(body, "book"),
                requiredString(body, "breachId"), body.get("action"), requiredString(body, "rationale"),
                requiredString(body, "agentRunId"), requiredString(body, "model"), requiredString(body, "promptVersion"));
    }

    private DecisionRequest readDecisionRequest(JsonNode body) {
        return new DecisionRequest(requiredString(body, "decidedBy"));
    }

    private AuditRequest readAuditRequest(JsonNode body) {
        return new AuditRequest(requiredString(body, "agentRunId"), nullableString(body, "breachId"),
                requiredInteger(body, "step"), requiredString(body, "tool"), requiredString(body, "argsSha256"),
                requiredString(body, "responseSha256"), requiredString(body, "model"),
                requiredString(body, "promptVersion"), requiredInteger(body, "inputTokens"),
                requiredInteger(body, "outputTokens"), requiredLong(body, "latencyMs"));
    }

    private void validateAction(JsonNode action) {
        if (action == null || !action.isObject()) {
            throw new IllegalArgumentException("action must be an object");
        }
        String type = requiredString(action, "type");
        if (!Set.of("BUY_PROTECTION", "SELL_PROTECTION", "REDUCE_POSITION", "NO_ACTION").contains(type)) {
            throw new IllegalArgumentException("invalid action type");
        }
        if (type.equals("NO_ACTION")) {
            requireExactFields(action, Set.of("type"));
            return;
        }
        requireExactFields(action, Set.of("type", "target", "notional", "tenorYears"));
        String target = requiredString(action, "target");
        if (!Set.of("IG", "HY").contains(target) && !target.matches("[A-Za-z0-9._-]{1,100}")) {
            throw new IllegalArgumentException("invalid target");
        }
        JsonNode notional = action.get("notional");
        if (notional == null || !notional.isObject() || notional.get("value") == null
                || !notional.get("value").isNumber() || notional.get("value").asDouble() <= 0
                || notional.get("unit") == null || !notional.get("unit").asString().equals("USD")) {
            throw new IllegalArgumentException("notional must be positive USD");
        }
        JsonNode tenor = action.get("tenorYears");
        if (tenor == null || !tenor.isIntegralNumber() || !Set.of(1, 3, 5, 7, 10).contains(tenor.asInt())) {
            throw new IllegalArgumentException("tenorYears must be an existing tenor");
        }
    }

    private void validateAudit(AuditRequest request) {
        if (!request.argsSha256().matches("[0-9a-f]{64}")
                || !request.responseSha256().matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("hashes must be 64 lowercase hexadecimal characters");
        }
        if (request.step() < 0 || request.inputTokens() < 0 || request.outputTokens() < 0 || request.latencyMs() < 0) {
            throw new IllegalArgumentException("audit counts and latency must be non-negative");
        }
    }

    private void requireToken(String actual, String expected) {
        if (actual == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "token required");
        }
        if (expected == null || expected.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "role is not configured");
        }
        if (!MessageDigest.isEqual(actual.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "wrong token role");
        }
    }

    private void requireExactFields(JsonNode node, Set<String> allowed, String... optional) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("request must be an object");
        }
        node.properties().forEach(entry -> {
            if (!allowed.contains(entry.getKey())) {
                throw new IllegalArgumentException("unknown field: " + entry.getKey());
            }
        });
        Set<String> optionalFields = Set.of(optional);
        for (String field : allowed) {
            if (node.get(field) == null && !optionalFields.contains(field)) {
                throw new IllegalArgumentException("missing field: " + field);
            }
        }
    }

    private String requiredString(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new IllegalArgumentException(field + " must be a non-empty string");
        }
        return value.asString();
    }

    private String nullableString(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isString()) {
            throw new IllegalArgumentException(field + " must be a string or null");
        }
        return value.asString();
    }

    private int requiredInteger(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(field + " must be an integer");
        }
        return value.asInt();
    }

    private long requiredLong(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException(field + " must be an integer");
        }
        return value.asLong();
    }

    private JsonNode readJson(String value) {
        try {
            return json.readTree(value);
        } catch (Exception exception) {
            throw new IllegalStateException("Stored proposal action is invalid JSON", exception);
        }
    }

}
