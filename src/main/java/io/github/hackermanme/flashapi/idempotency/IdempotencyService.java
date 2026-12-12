package io.github.hackermanme.flashapi.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    /** Status of a key whose request is still running. */
    static final int PENDING = 0;
    private static final int PENDING_MINUTES = 5;

    private final IdempotencyRepository repository;
    private final ObjectMapper objectMapper;
    private final int ttlHours;

    public IdempotencyService(IdempotencyRepository repository,
                             ObjectMapper objectMapper,
                             IdempotencyProperties properties) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.ttlHours = properties.getTtlHours();
    }

    public Optional<IdempotencyRecord> checkKey(String idempotencyKey,
                                                String requestPath,
                                                String requestMethod,
                                                String requestBody) {
        Optional<IdempotencyRecord> existing = repository.findByIdempotencyKey(idempotencyKey);

        if (existing.isEmpty() || existing.get().getExpiresAt().isBefore(Instant.now())) {
            return Optional.empty();
        }

        IdempotencyRecord record = existing.get();

        if (!record.getRequestPath().equals(requestPath)) {
            throw new IdempotencyConflictException(
                "Idempotency key '" + idempotencyKey + "' was used for " +
                record.getRequestMethod() + " " + record.getRequestPath() +
                " but now used for " + requestMethod + " " + requestPath
            );
        }

        if (!record.getRequestMethod().equals(requestMethod)) {
            throw new IdempotencyConflictException(
                "Idempotency key '" + idempotencyKey + "' was used for " +
                record.getRequestMethod() + " but now used for " + requestMethod
            );
        }

        if (requestBody != null && !fingerprint(requestBody).equals(record.getRequestBody())) {
            throw new IdempotencyConflictException(
                "Idempotency key '" + idempotencyKey + "' reused with different request body"
            );
        }

        log.debug("Idempotency key '{}' found, replaying response", idempotencyKey);
        return Optional.of(record);
    }

    /**
     * Returns the record already held for this key, or reserves the key and returns empty.
     * The unique column rejects a second reservation made at the same time.
     */
    @Transactional
    public Optional<IdempotencyRecord> reserve(String key, String path, String method, String body) {
        Optional<IdempotencyRecord> found = repository.findByIdempotencyKey(key);
        if (found.isPresent()) {
            if (!found.get().getExpiresAt().isBefore(Instant.now())) {
                return checkKey(key, path, method, body);
            }
            repository.delete(found.get());
            repository.flush();
        }
        Instant now = Instant.now();
        // shortcut: a request running longer than PENDING_MINUTES can be replayed, raise it if that happens
        repository.saveAndFlush(new IdempotencyRecord(key, path, method, fingerprint(body), PENDING,
                null, null, now, now.plus(PENDING_MINUTES, ChronoUnit.MINUTES)));
        return Optional.empty();
    }

    /** Frees a reserved key so that a failed request can be retried. */
    @Transactional
    public void release(String key) {
        repository.findByIdempotencyKey(key)
                .filter(record -> record.getResponseStatus() == PENDING)
                .ifPresent(repository::delete);
    }

    @Transactional
    public void storeResponse(String idempotencyKey,
                             String requestPath,
                             String requestMethod,
                             String requestBody,
                             int responseStatus,
                             String responseBody,
                             Map<String, String> responseHeaders) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(ttlHours, ChronoUnit.HOURS);

        String headersJson;
        try {
            headersJson = objectMapper.writeValueAsString(responseHeaders);
        } catch (Exception e) {
            log.warn("Failed to serialize response headers, storing empty map", e);
            headersJson = "{}";
        }

        IdempotencyRecord record = repository.findByIdempotencyKey(idempotencyKey).orElse(null);
        if (record == null) {
            record = new IdempotencyRecord(idempotencyKey, requestPath, requestMethod,
                    fingerprint(requestBody), responseStatus, responseBody, headersJson, now, expiresAt);
        } else {
            record.complete(responseStatus, responseBody, headersJson, expiresAt);
        }

        repository.save(record);
        log.debug("Stored idempotency key '{}' with TTL {}h", idempotencyKey, ttlHours);
    }

    byte[] errorBody(String code, String message) {
        try {
            return objectMapper.writeValueAsBytes(Map.of("error", Map.of("code", code, "message", message)));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, String> parseResponseHeaders(String headersJson) {
        if (headersJson == null || headersJson.isEmpty() || headersJson.equals("{}")) {
            return new HashMap<>();
        }

        try {
            return objectMapper.readValue(headersJson,
                objectMapper.getTypeFactory().constructMapType(HashMap.class, String.class, String.class));
        } catch (Exception e) {
            log.warn("Failed to parse response headers JSON, returning empty map", e);
            return new HashMap<>();
        }
    }

    @Transactional
    public int cleanupExpired() {
        int deleted = repository.deleteExpired(Instant.now());
        if (deleted > 0) {
            log.info("Idempotency cleanup: removed {} expired keys", deleted);
        }
        return deleted;
    }

    /** Request bodies may hold passwords: only their hash is kept. */
    private String fingerprint(String body) {
        return sha256(normalizeJson(body));
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String normalizeJson(String json) {
        if (json == null || json.isEmpty()) {
            return "";
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            return objectMapper.writeValueAsString(parsed);
        } catch (Exception e) {
            return json.trim();
        }
    }
}
