package dev.creditrisklab.service.runs;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static dev.creditrisklab.service.runs.RunModels.RunResult;

/** Test-only handler with gates and counters for lifecycle concurrency tests. */
public final class ControlledRunHandler implements RunHandler {
    private final String kind;
    private final JsonMapper mapper;
    private final ConcurrentHashMap<String, AtomicInteger> calls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CountDownLatch> entered = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CountDownLatch> releases = new ConcurrentHashMap<>();

    public ControlledRunHandler(String kind, JsonMapper mapper) { this.kind = kind; this.mapper = mapper; }
    @Override public String kind() { return kind; }

    public void reset() {
        releases.values().forEach(latch -> latch.countDown());
        calls.clear(); entered.clear(); releases.clear();
    }
    public int calls(String key) { return calls.getOrDefault(key, new AtomicInteger()).get(); }
    public CountDownLatch entered(String key, int count) {
        return entered.computeIfAbsent(key, ignored -> new CountDownLatch(count));
    }
    public void release(String key) { releases.computeIfAbsent(key, ignored -> new CountDownLatch(1)).countDown(); }
    public void releaseAll() { releases.values().forEach(CountDownLatch::countDown); }

    @Override
    public List<RunResult> execute(String canonicalInput, CancellationToken cancellationToken) throws Exception {
        JsonNode root = mapper.readTree(canonicalInput);
        JsonNode request = root.path("request");
        String key = request.path("key").asText("default");
        String mode = request.path("mode").asText("success");
        int call = calls.computeIfAbsent(key, ignored -> new AtomicInteger()).incrementAndGet();
        entered.computeIfAbsent(key, ignored -> new CountDownLatch(1)).countDown();
        if ((mode.equals("block") || mode.equals("block-first") || mode.startsWith("ignore-cancel-")) && call == 1) {
            CountDownLatch gate = releases.computeIfAbsent(key, ignored -> new CountDownLatch(1));
            entered.computeIfAbsent(key, ignored -> new CountDownLatch(1)).countDown();
            if (mode.startsWith("ignore-cancel-")) {
                while (gate.getCount() > 0) {
                    try { gate.await(50, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException ignored) { /* deliberately simulate an uninterruptible handler */ }
                }
            }
            else while (!gate.await(50, TimeUnit.MILLISECONDS)) cancellationToken.throwIfCancelled();
        }
        if (mode.equals("sleep")) {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.path("sleepMs").asLong(0));
            while (System.nanoTime() < until) {
                cancellationToken.throwIfCancelled();
                Thread.sleep(25);
            }
        }
        if (mode.equals("throw") || mode.equals("throw-first") && call == 1
                || mode.equals("ignore-cancel-fail") && call == 1) {
            throw new IllegalStateException("synthetic handler failure");
        }
        if (!mode.startsWith("ignore-cancel-")) cancellationToken.throwIfCancelled();
        double value = call;
        return List.of(new RunResult(key, "VAR_99", "ALL", value, "USD"));
    }
}
