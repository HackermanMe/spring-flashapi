package io.github.hackermanme.flashapi.ratelimit;

import java.time.Duration;

/** Counts requests. Declare one as a bean to count them somewhere else. */
@FunctionalInterface
public interface RateLimitStore {

    /**
     * @param count   requests in the current window, this one included
     * @param resetIn time left before the count starts again from zero
     */
    record Hits(long count, Duration resetIn) {}

    /** Counts one request, atomically. The first one for a key opens its window. */
    Hits hit(String key, Duration window);
}
