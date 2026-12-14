package dev.creditrisklab.service.limits;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Stable request and response shapes for proposal and audit endpoints. */
public final class ProposalModels {
    private ProposalModels() {}

    public record CreateProposalRequest(
            String asOf,
            String book,
            String breachId,
            JsonNode action,
            String rationale,
            String agentRunId,
            String model,
            String promptVersion) {}

    public record DecisionRequest(String decidedBy) {}

    public record Notional(double value, String unit) {}

    public record ProposalResponse(
            String proposalId,
            String breachId,
            LocalDate asOf,
            String book,
            String measure,
            String name,
            String limitsVersion,
            JsonNode action,
            String rationale,
            String agentRunId,
            String model,
            String promptVersion,
            String status,
            Instant createdAt,
            String decidedBy,
            Instant decidedAt) {}

    public record CreatedProposalResponse(
            String proposalId,
            String breachId,
            LocalDate asOf,
            String book,
            String measure,
            String name,
            String limitsVersion,
            JsonNode action,
            String rationale,
            String agentRunId,
            String model,
            String promptVersion,
            String status) {}

    public record CreatedProposal(CreatedProposalResponse proposal, boolean created) {}

    public record DecisionResponse(String proposalId, String status, String decidedBy, Instant decidedAt) {}

    public record ProposalListResponse(Count pending, List<ProposalResponse> proposals) {}

    public record Count(long value, String unit) {}

    public record AuditRequest(
            String agentRunId,
            String breachId,
            Integer step,
            String tool,
            String argsSha256,
            String responseSha256,
            String model,
            String promptVersion,
            Integer inputTokens,
            Integer outputTokens,
            Long latencyMs) {}

    public record AuditResponse(
            Count auditId,
            String agentRunId,
            String breachId,
            Count step,
            String tool,
            String argsSha256,
            String responseSha256,
            String model,
            String promptVersion,
            Count inputTokens,
            Count outputTokens,
            String latencyMs,
            Instant ts) {}

    public record AuditCreatedResponse(Count auditId) {}
}
