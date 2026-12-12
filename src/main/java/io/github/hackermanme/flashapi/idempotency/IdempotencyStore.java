package io.github.hackermanme.flashapi.idempotency;

import java.util.Optional;

/** Keeps idempotency keys and the answers to replay. Declare one as a bean to keep them somewhere else. */
public interface IdempotencyStore {

    /** The record of this key, unless it has expired. */
    Optional<IdempotencyRecord> find(String key);

    /**
     * Keeps this record if its key is free, atomically: of two simultaneous calls, one at most succeeds.
     *
     * @return empty when the key was free, otherwise the record that holds it
     */
    Optional<IdempotencyRecord> reserve(IdempotencyRecord pending);

    /** Replaces the record of the same key. */
    void save(IdempotencyRecord completed);

    /** Frees a key, so that the request can be sent again. */
    void release(String key);

    /** For the stores that do not expire records by themselves. Returns how many were removed. */
    default int deleteExpired() {
        return 0;
    }
}
