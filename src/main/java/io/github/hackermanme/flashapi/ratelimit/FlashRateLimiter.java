package io.github.hackermanme.flashapi.ratelimit;

import io.github.hackermanme.flashapi.registry.EntityMetadata;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Optional;

/**
 * Fixed-window limit per entity and client. Extend it to tell clients apart by something else than
 * their address, implement {@link RateLimitStore} to count somewhere else.
 */
public class FlashRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(FlashRateLimiter.class);

    public record Decision(boolean allowed, int remaining, int resetSeconds) {}

    private final RateLimitStore store;
    private volatile long lastWarning;

    public FlashRateLimiter() {
        this(new MemoryRateLimitStore());
    }

    public FlashRateLimiter(RateLimitStore store) {
        this.store = store;
    }

    /** Who the request is counted for, null for no limit. */
    protected String clientOf(HttpServletRequest request) {
        // X-Forwarded-For is client-controlled; behind a proxy set server.forward-headers-strategy
        return request.getRemoteAddr();
    }

    /** Counts this request. Empty when there is no limit for it. */
    public final Optional<Decision> check(EntityMetadata meta, HttpServletRequest request) {
        if (!meta.rateLimitEnabled()) return Optional.empty();
        String client = clientOf(request);
        if (client == null) return Optional.empty();
        RateLimitStore.Hits hits;
        try {
            hits = store.hit(meta.path() + ":" + client, Duration.ofSeconds(meta.rateLimitWindow()));
        } catch (RuntimeException e) {
            // a limit protects the service: losing the counter must not be what stops it
            warn(e);
            return Optional.empty();
        }
        long remaining = Math.max(0, meta.rateLimitRequests() - hits.count());
        // rounded up: a client that waits this long never comes back too early
        long reset = Math.max(1, hits.resetIn().plusMillis(999).toSeconds());
        return Optional.of(new Decision(hits.count() <= meta.rateLimitRequests(), (int) remaining, (int) reset));
    }

    private void warn(RuntimeException e) {
        long now = System.currentTimeMillis();
        if (now - lastWarning < 10_000) return;
        lastWarning = now;
        log.warn("FlashAPI: the rate limit store is unavailable, requests are not limited", e);
    }
}
