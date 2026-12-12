package io.github.hackermanme.flashapi.redis;

import io.github.hackermanme.flashapi.ratelimit.RateLimitStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

public final class RedisRateLimitStore implements RateLimitStore {

    /** In one script: a counter left without its expiry would block the client for good. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> HIT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return {count, redis.call('PTTL', KEYS[1])}
            """, List.class);

    private final StringRedisTemplate redis;
    private final String prefix;

    public RedisRateLimitStore(StringRedisTemplate redis, String prefix) {
        this.redis = redis;
        this.prefix = prefix;
    }

    @Override
    public Hits hit(String key, Duration window) {
        List<?> answer = redis.execute(HIT, List.of(prefix + key), String.valueOf(window.toMillis()));
        return new Hits(((Number) answer.get(0)).longValue(),
                Duration.ofMillis(Math.max(0, ((Number) answer.get(1)).longValue())));
    }
}
