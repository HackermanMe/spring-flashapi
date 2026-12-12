package io.github.hackermanme.flashapi.redis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.hackermanme.flashapi.idempotency.IdempotencyRecord;
import io.github.hackermanme.flashapi.idempotency.IdempotencyStore;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Records disappear by themselves when they expire. */
public final class RedisIdempotencyStore implements IdempotencyStore {

    /** Instants as milliseconds: the application's mapper may not know dates. */
    private record Entry(String path, String method, String body, int status, String responseBody,
                         String headers, long createdAt, long expiresAt) {}

    private final StringRedisTemplate redis;
    private final String prefix;
    private final ObjectMapper json;

    public RedisIdempotencyStore(StringRedisTemplate redis, String prefix, ObjectMapper json) {
        this.redis = redis;
        this.prefix = prefix;
        this.json = json;
    }

    @Override
    public Optional<IdempotencyRecord> find(String key) {
        return Optional.ofNullable(redis.opsForValue().get(prefix + key)).map(value -> read(key, value));
    }

    @Override
    public Optional<IdempotencyRecord> reserve(IdempotencyRecord pending) {
        while (true) {
            Boolean free = redis.opsForValue().setIfAbsent(
                    prefix + pending.getIdempotencyKey(), write(pending), timeLeft(pending));
            if (Boolean.TRUE.equals(free)) return Optional.empty();
            Optional<IdempotencyRecord> held = find(pending.getIdempotencyKey());
            // gone in between: it has just expired or been released
            if (held.isPresent()) return held;
        }
    }

    @Override
    public void save(IdempotencyRecord completed) {
        redis.opsForValue().set(prefix + completed.getIdempotencyKey(), write(completed), timeLeft(completed));
    }

    @Override
    public void release(String key) {
        redis.delete(prefix + key);
    }

    private static Duration timeLeft(IdempotencyRecord record) {
        Duration left = Duration.between(Instant.now(), record.getExpiresAt());
        return left.isPositive() ? left : Duration.ofMillis(1);
    }

    private String write(IdempotencyRecord record) {
        try {
            return json.writeValueAsString(new Entry(record.getRequestPath(), record.getRequestMethod(),
                    record.getRequestBody(), record.getResponseStatus(), record.getResponseBody(),
                    record.getResponseHeaders(), record.getCreatedAt().toEpochMilli(),
                    record.getExpiresAt().toEpochMilli()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private IdempotencyRecord read(String key, String value) {
        try {
            Entry entry = json.readValue(value, Entry.class);
            return new IdempotencyRecord(key, entry.path(), entry.method(), entry.body(), entry.status(),
                    entry.responseBody(), entry.headers(), Instant.ofEpochMilli(entry.createdAt()),
                    Instant.ofEpochMilli(entry.expiresAt()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable idempotency record in Redis", e);
        }
    }
}
