package io.github.hackermanme.flashapi.ratelimit;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Counts for one instance only. */
public final class MemoryRateLimitStore implements RateLimitStore {

    private record Window(long count, long endsAt) {}

    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();
    private volatile long lastCleanup;

    @Override
    public Hits hit(String key, Duration window) {
        long now = System.currentTimeMillis();
        // without this, every client address ever seen stays in memory
        if (now - lastCleanup >= 1000) {
            lastCleanup = now;
            windows.values().removeIf(old -> old.endsAt() <= now);
        }
        Window current = windows.compute(key, (k, open) -> open == null || open.endsAt() <= now
                ? new Window(1, now + window.toMillis())
                : new Window(open.count() + 1, open.endsAt()));
        return new Hits(current.count(), Duration.ofMillis(current.endsAt() - now));
    }

    int size() {
        return windows.size();
    }
}
