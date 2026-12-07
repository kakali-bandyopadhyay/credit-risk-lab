package dev.creditrisklab.service.runs;

import tools.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

public final class RunModels {
    private RunModels() {}
    public record RunResult(String positionId, String measure, String bucket, double value) {}
    public record RunView(String runId, String kind, String status, int attempt, boolean queued,
                          boolean stale, Instant startedAt, Instant execStartedAt, Instant finishedAt,
                          List<RunResult> results, JsonNode problem) {}
    public record AcceptedRun(String runId, String status, boolean queued) {}
}
