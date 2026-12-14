package dev.creditrisklab.service.runs;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import dev.creditrisklab.service.config.BookCurrency;

import static dev.creditrisklab.service.runs.RunModels.*;

@Service
public class RunService {
    private static final String MODEL_VERSION = "credit-risk-lab-v0.1";
    private final JdbcClient jdbc;
    private final JsonMapper mapper;
    private final TransactionTemplate transaction;
    private final Map<String, RunHandler> handlers;
    private final BookCurrency currency;
    private final ThreadPoolExecutor executor;
    private final Semaphore permits;
    private final java.util.concurrent.ScheduledExecutorService heartbeatExecutor = Executors.newScheduledThreadPool(1, Thread.ofVirtual().name("run-lease-", 0).factory());
    private final java.util.concurrent.ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("run-timeout-", 0).factory());
    private final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.ScheduledFuture<?>> heartbeatTasks = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<String, FutureTask<Void>> runTasks = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<String, AtomicBoolean> permitReleases = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<String, CancellationToken> cancellationTokens = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicInteger fencedHeartbeatUpdates = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    public RunService(JdbcClient jdbc, JsonMapper mapper, TransactionTemplate transaction, List<RunHandler> runHandlers,
            BookCurrency currency,
            @Value("${crl.runs.workers:4}") int workers,
            @Value("${crl.runs.queue:16}") int queueCapacity,
            @Value("${crl.runs.heartbeat:30s}") Duration heartbeatPeriod,
            @Value("${crl.runs.stale:2m}") Duration staleAfter,
            @Value("${crl.runs.max-queue-wait:10m}") Duration queueTimeout,
            @Value("${crl.runs.max-runtime:30m}") Duration runtimeTimeout) {
        this.jdbc = jdbc; this.mapper = mapper; this.transaction = transaction; this.currency = currency;
        this.handlers = runHandlers.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                RunHandler::kind, Function.identity()));
        if (workers < 1 || queueCapacity < 0) throw new IllegalArgumentException("invalid run executor sizing");
        this.executor = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)), Thread.ofVirtual().factory(),
                new ThreadPoolExecutor.AbortPolicy());
        this.permits = new Semaphore(workers + queueCapacity);
        this.heartbeatPeriod = heartbeatPeriod;
        this.staleAfter = staleAfter;
        this.queueTimeout = queueTimeout;
        this.runtimeTimeout = runtimeTimeout;
        timer.scheduleAtFixedRate(this::expireRuns, 1, 1, TimeUnit.SECONDS);
    }

    private final Duration heartbeatPeriod;
    private final Duration staleAfter;
    private final Duration queueTimeout;
    private final Duration runtimeTimeout;

    public Submission submit(String kind, JsonNode request, boolean retry) {
        RunHandler handler = handlers.get(kind);
        if (handler == null) throw new RunNotImplementedException(kind);
        handler.validate(request);
        String canonical = canonical(kind, request);
        String id = sha256(canonical);
        RunRow existing = find(id);
        if (existing != null) {
            if ("RUNNING".equals(existing.status())) {
                if (isStale(existing.heartbeatAt())) return new Submission(takeover(existing, handler), true);
                return new Submission(view(existing, false), true);
            }
            if ("SUCCEEDED".equals(existing.status()) || !retry) return new Submission(view(existing, false), false);
            return new Submission(retry(existing, handler), true);
        }
        acquireSlot();
        Integer attempt;
        try { attempt = jdbc.sql("""
                INSERT INTO run (run_id, kind, canonical_input, model_version, status, attempt, started_at, heartbeat_at)
                VALUES (:id, :kind, CAST(:input AS jsonb), :version, 'RUNNING', 1, now(), now())
                ON CONFLICT (run_id) DO NOTHING RETURNING attempt
                """).param("id", id).param("kind", kind).param("input", canonical).param("version", MODEL_VERSION)
                .query(Integer.class).optional().orElse(null); }
        catch (RuntimeException ex) { permits.release(); throw ex; }
        if (attempt == null) {
            permits.release();
            RunRow raced = find(id);
            if (raced == null) throw new IllegalStateException("run insert race lost but row is missing");
            return submit(kind, request, retry);
        }
        reservePermit(id, attempt);
        enqueue(id, attempt, handler, canonical);
        return new Submission(get(id), true);
    }

    public RunView get(String id) {
        RunRow row = find(id);
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found");
        return view(row, false);
    }

    /** Uses the same input canonicalisation and digest as POST /api/v1/{kind}/runs. */
    public String canonicalRunId(String kind, JsonNode request) {
        return sha256(canonical(kind, request));
    }

    /** Returns the current run view without translating a missing id into HTTP 404. */
    public RunView findRun(String id) {
        RunRow row = find(id);
        return row == null ? null : view(row, false);
    }

    private RunView takeover(RunRow row, RunHandler handler) {
        acquireSlot();
        Integer attempt;
        try { attempt = jdbc.sql("""
                UPDATE run SET attempt = attempt + 1, started_at = now(), exec_started_at = NULL,
                    heartbeat_at = now(), finished_at = NULL, error = NULL
                WHERE run_id = :id AND status = 'RUNNING'
                  AND heartbeat_at < now() - (:staleMs * interval '1 millisecond')
                RETURNING attempt
                """).param("id", row.id()).param("staleMs", staleAfter.toMillis()).query(Integer.class).optional().orElse(null); }
        catch (RuntimeException ex) { permits.release(); throw ex; }
        if (attempt == null) { permits.release(); return get(row.id()); }
        cancelAttempt(row.id(), row.attempt());
        reservePermit(row.id(), attempt);
        enqueue(row.id(), attempt, handler, row.canonicalInput());
        return get(row.id());
    }

    private RunView retry(RunRow row, RunHandler handler) {
        acquireSlot();
        Integer attempt;
        try { attempt = jdbc.sql("""
                UPDATE run SET status = 'RUNNING', attempt = attempt + 1, started_at = now(),
                    exec_started_at = NULL, heartbeat_at = now(), finished_at = NULL, error = NULL
                WHERE run_id = :id AND status = 'FAILED' RETURNING attempt, canonical_input::text
                """).param("id", row.id()).query((rs, n) -> new RetryRow(rs.getInt(1), rs.getString(2)))
                .optional().map(RetryRow::attempt).orElse(null); }
        catch (RuntimeException ex) { permits.release(); throw ex; }
        if (attempt == null) { permits.release(); return get(row.id()); }
        reservePermit(row.id(), attempt);
        enqueue(row.id(), attempt, handler, row.canonicalInput());
        return get(row.id());
    }

    private void enqueue(String id, int attempt, RunHandler handler, String canonicalInput) {
        String key = taskKey(id, attempt);
        cancellationTokens.put(key, new CancellationToken());
        FutureTask<Void> task = new FutureTask<>(() -> { execute(id, attempt, handler, canonicalInput); return null; });
        try {
            scheduleHeartbeat(id, attempt);
            runTasks.put(key, task);
            executor.execute(task);
        } catch (RuntimeException ex) {
            finish(id, attempt, "FAILED", problem("submit-rejected", "Run submission was rejected."), List.of());
            runTasks.remove(key);
            var heartbeat = heartbeatTasks.remove(key);
            if (heartbeat != null) heartbeat.cancel(false);
            cancellationTokens.remove(key);
            releasePermit(id, attempt);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "run submission was rejected");
        }
    }

    private void execute(String id, int attempt, RunHandler handler, String canonicalInput) {
        int claimed = jdbc.sql("UPDATE run SET exec_started_at = now(), heartbeat_at = now() WHERE run_id = :id AND attempt = :attempt AND status = 'RUNNING' RETURNING attempt")
                .param("id", id).param("attempt", attempt).query(Integer.class).optional().orElse(0);
        String key = taskKey(id, attempt);
        if (claimed == 0) { releasePermit(id, attempt); runTasks.remove(key); cancellationTokens.remove(key); return; }
        try {
            List<RunResult> results = handler.execute(canonicalInput, cancellationTokens.get(key));
            finish(id, attempt, "SUCCEEDED", null, results == null ? List.of() : results);
        } catch (Exception ex) {
            if (!(ex instanceof FencedOutException)) finish(id, attempt, "FAILED", problem("run-failed", safeMessage(ex)), List.of());
        } finally {
            releasePermit(id, attempt);
            runTasks.remove(key);
            cancellationTokens.remove(key);
        }
    }

    private boolean finish(String id, int attempt, String status, JsonNode error, List<RunResult> results) {
        try {
            transaction.executeWithoutResult(tx -> {
                int updated = jdbc.sql("UPDATE run SET status = :status, finished_at = now(), error = CAST(:error AS jsonb) WHERE run_id = :id AND attempt = :attempt AND status = 'RUNNING'")
                        .param("status", status).param("error", error == null ? null : write(error))
                        .param("id", id).param("attempt", attempt).update();
                if (updated == 0) throw new FencedOutException();
                for (RunResult result : results) {
                    String expectedUnit = MeasureUnits.unitFor(result.measure(), currency);
                    if (!expectedUnit.equals(result.unit()) || !MeasureUnits.isKnownUnit(result.unit(), currency)) {
                        throw new IllegalArgumentException("invalid unit for measure " + result.measure() + ": " + result.unit());
                    }
                    jdbc.sql("INSERT INTO risk_result (run_id, attempt, position_id, measure, bucket, value, unit) VALUES (:id, :attempt, :position, :measure, :bucket, :value, :unit)")
                            .param("id", id).param("attempt", attempt).param("position", result.positionId())
                            .param("measure", result.measure()).param("bucket", result.bucket()).param("value", result.value())
                            .param("unit", result.unit()).update();
                }
            });
            return true;
        } catch (FencedOutException ignored) {
            return false;
        } finally {
            var task = heartbeatTasks.remove(id + ":" + attempt);
            if (task != null) task.cancel(false);
        }
    }

    private void scheduleHeartbeat(String id, int attempt) {
        String key = id + ":" + attempt;
        var future = heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (closed.get()) return;
            int n = jdbc.sql("UPDATE run SET heartbeat_at = now() WHERE run_id = :id AND attempt = :attempt AND status = 'RUNNING'")
                    .param("id", id).param("attempt", attempt).update();
            if (n == 0) {
                fencedHeartbeatUpdates.incrementAndGet();
                var task = heartbeatTasks.remove(key);
                if (task != null) task.cancel(false);
            }
        }, heartbeatPeriod.toMillis(), heartbeatPeriod.toMillis(), TimeUnit.MILLISECONDS);
        heartbeatTasks.put(key, future);
    }

    int fencedHeartbeatUpdateCount() { return fencedHeartbeatUpdates.get(); }
    boolean heartbeatTaskCancelled(String id, int attempt) {
        var task = heartbeatTasks.get(id + ":" + attempt);
        return task == null || task.isCancelled();
    }

    private void expireRuns() {
        if (closed.get()) return;
        List<RunRow> active = jdbc.sql("SELECT run_id, kind, status, attempt, started_at, exec_started_at, heartbeat_at, finished_at, error::text, canonical_input::text FROM run WHERE status = 'RUNNING'")
                .query((rs, n) -> row(rs)).list();
        Instant now = Instant.now();
        for (RunRow row : active) {
            boolean queueExpired = row.execStartedAt() == null && row.startedAt().plus(queueTimeout).isBefore(now);
            boolean runtimeExpired = row.execStartedAt() != null && row.execStartedAt().plus(runtimeTimeout).isBefore(now);
            if (queueExpired || runtimeExpired) {
                boolean failed = finish(row.id(), row.attempt(), "FAILED", problem(queueExpired ? "queue-timeout" : "run-timeout",
                        queueExpired ? "Run exceeded the queue wait limit." : "Run exceeded the runtime limit."), List.of());
                if (failed) cancelAttempt(row.id(), row.attempt());
            }
        }
    }

    private void acquireSlot() {
        if (!permits.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "run-capacity; retry after 30 seconds");
        }
    }

    private void reservePermit(String id, int attempt) { permitReleases.put(taskKey(id, attempt), new AtomicBoolean()); }
    private void releasePermit(String id, int attempt) {
        AtomicBoolean released = permitReleases.remove(taskKey(id, attempt));
        if (released != null && released.compareAndSet(false, true)) permits.release();
    }
    private void cancelAttempt(String id, int attempt) {
        String key = taskKey(id, attempt);
        FutureTask<Void> task = runTasks.remove(key);
        CancellationToken cancellation = cancellationTokens.remove(key);
        if (cancellation != null) cancellation.cancel();
        if (task != null) {
            executor.remove(task);
            task.cancel(true);
        }
        releasePermit(id, attempt);
    }
    private static String taskKey(String id, int attempt) { return id + ":" + attempt; }

    private RunView view(RunRow row, boolean queued) {
        boolean stale = "RUNNING".equals(row.status()) && isStale(row.heartbeatAt());
        List<RunResult> results = null;
        if ("SUCCEEDED".equals(row.status())) {
            results = jdbc.sql("SELECT rr.position_id, rr.measure, rr.bucket, rr.value, rr.unit FROM risk_result rr JOIN run r ON rr.run_id = r.run_id AND rr.attempt = r.attempt WHERE r.run_id = :id AND r.status = 'SUCCEEDED' ORDER BY rr.position_id, rr.measure, rr.bucket")
                    .param("id", row.id()).query((rs, n) -> new RunResult(rs.getString(1), rs.getString(2), rs.getString(3), rs.getDouble(4), rs.getString(5))).list();
        }
        boolean isQueued = "RUNNING".equals(row.status()) && row.execStartedAt() == null;
        return new RunView(row.id(), row.kind(), row.status(), new CountValue(row.attempt(), "count"), isQueued, stale,
                row.startedAt(), row.execStartedAt(), row.finishedAt(), results,
                row.error() == null ? null : readJson(row.error()));
    }

    private RunRow find(String id) {
        try { return jdbc.sql("SELECT run_id, kind, status, attempt, started_at, exec_started_at, heartbeat_at, finished_at, error::text, canonical_input::text FROM run WHERE run_id = :id")
                .param("id", id).query((rs, n) -> row(rs)).single(); }
        catch (EmptyResultDataAccessException ex) { return null; }
    }
    private RunRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RunRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                rs.getTimestamp(5).toInstant(), rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(),
                rs.getTimestamp(7).toInstant(), rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant(),
                rs.getString(9), rs.getString(10));
    }
    private boolean isStale(Instant heartbeat) { return heartbeat.plus(staleAfter).isBefore(Instant.now()); }
    private JsonNode problem(String type, String detail) {
        ObjectNode node = mapper.createObjectNode(); node.put("type", "urn:crl:problem:" + type); node.put("title", type);
        node.put("status", 422); node.put("detail", detail); return node;
    }
    private String safeMessage(Exception ex) { return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(); }
    private String canonical(String kind, JsonNode request) {
        ObjectNode root = mapper.createObjectNode(); root.put("kind", kind); root.put("modelVersion", MODEL_VERSION);
        root.set("request", sort(request)); return write(root);
    }
    private JsonNode sort(JsonNode node) {
        if (node == null || !node.isContainer()) return node;
        if (node.isArray()) { var array = mapper.createArrayNode(); node.forEach(child -> array.add(sort(child))); return array; }
        ObjectNode sorted = mapper.createObjectNode();
        List<String> keys = node.properties().stream().map(java.util.Map.Entry::getKey).sorted().toList();
        keys.forEach(key -> sorted.set(key, sort(node.get(key)))); return sorted;
    }
    private String write(Object value) { try { return mapper.writeValueAsString(value); } catch (JacksonException ex) { throw new IllegalStateException(ex); } }
    private JsonNode readJson(String value) { try { return mapper.readTree(value); } catch (JacksonException ex) { throw new IllegalStateException(ex); } }
    private static String sha256(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    record RunRow(String id, String kind, String status, int attempt, Instant startedAt, Instant execStartedAt,
                  Instant heartbeatAt, Instant finishedAt, String error, String canonicalInput) {}
    public record Submission(RunView view, boolean accepted) {}
    private record RetryRow(int attempt, String canonicalInput) {}
    static final class FencedOutException extends RuntimeException {}
    public static final class RunNotImplementedException extends RuntimeException {
        private final String kind;
        public RunNotImplementedException(String kind) { super("No run handler is registered for kind: " + kind); this.kind = kind; }
        public String kind() { return kind; }
    }

    @PreDestroy
    void shutdown() {
        closed.set(true);
        timer.shutdownNow(); heartbeatExecutor.shutdownNow(); executor.shutdownNow();
    }
}
