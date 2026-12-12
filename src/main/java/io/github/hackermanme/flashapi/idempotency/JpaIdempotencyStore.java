package io.github.hackermanme.flashapi.idempotency;

import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/** In the {@code flash_idempotency_keys} table. */
@Transactional
public class JpaIdempotencyStore implements IdempotencyStore {

    private final IdempotencyRepository repository;

    public JpaIdempotencyStore(IdempotencyRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<IdempotencyRecord> find(String key) {
        return repository.findByIdempotencyKey(key).filter(found -> !found.getExpiresAt().isBefore(Instant.now()));
    }

    /** The unique column refuses the second of two simultaneous reservations with an exception. */
    @Override
    public Optional<IdempotencyRecord> reserve(IdempotencyRecord pending) {
        Optional<IdempotencyRecord> found = repository.findByIdempotencyKey(pending.getIdempotencyKey());
        if (found.isPresent()) {
            if (!found.get().getExpiresAt().isBefore(Instant.now())) return found;
            repository.delete(found.get());
            repository.flush();
        }
        repository.saveAndFlush(pending);
        return Optional.empty();
    }

    @Override
    public void save(IdempotencyRecord completed) {
        repository.findByIdempotencyKey(completed.getIdempotencyKey()).ifPresentOrElse(
                held -> held.complete(completed.getResponseStatus(), completed.getResponseBody(),
                        completed.getResponseHeaders(), completed.getExpiresAt()),
                () -> repository.save(completed));
    }

    @Override
    public void release(String key) {
        repository.findByIdempotencyKey(key)
                .filter(held -> held.getResponseStatus() == IdempotencyService.PENDING)
                .ifPresent(repository::delete);
    }

    @Override
    public int deleteExpired() {
        return repository.deleteExpired(Instant.now());
    }
}
