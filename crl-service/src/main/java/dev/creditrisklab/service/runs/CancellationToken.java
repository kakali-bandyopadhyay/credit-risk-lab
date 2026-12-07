package dev.creditrisklab.service.runs;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CancellationToken {
    private final AtomicBoolean cancelled = new AtomicBoolean();
    public boolean isCancelled() { return cancelled.get() || Thread.currentThread().isInterrupted(); }
    public void cancel() { cancelled.set(true); }
    public void throwIfCancelled() {
        if (isCancelled()) throw new CancellationException("run attempt was cancelled or fenced out");
    }
}
