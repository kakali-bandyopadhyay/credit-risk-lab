package dev.creditrisklab.service.runs;

import tools.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

public final class RunModels {
    private RunModels() {}
    public record RunResult(String positionId, String measure, String bucket, double value, String unit) {}
    public record CountValue(int value, String unit) {}
    public record RunView(String runId, String kind, String status, CountValue attempt, boolean queued,
                          boolean stale, Instant startedAt, Instant execStartedAt, Instant finishedAt,
                          List<RunResult> results, JsonNode problem) {}
    public record AcceptedRun(String runId, String status, boolean queued) {}
}
