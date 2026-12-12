package io.github.hackermanme.flashapi.ratelimit.jdbc;

import io.github.hackermanme.flashapi.ratelimit.RateLimitStore;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/** Counts in the application's database, one short transaction per request. */
public final class JdbcRateLimitStore implements RateLimitStore {

    private static final int ATTEMPTS = 3;

    private final EntityManager entityManager;
    private final TransactionTemplate transaction;
    private volatile long lastCleanup;

    public JdbcRateLimitStore(EntityManager entityManager, PlatformTransactionManager transactionManager) {
        this.entityManager = entityManager;
        this.transaction = new TransactionTemplate(transactionManager);
        // the count stays even when the request is rolled back
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Hits hit(String key, Duration window) {
        // hashed: a key can be longer than the column
        String id = sha256(key);
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.execute(status -> count(id, window));
            } catch (PersistenceException | DataAccessException e) {
                // another request opened the same window first: now it can be counted in it
                if (attempt == ATTEMPTS) throw e;
            }
        }
    }

    private Hits count(String id, Duration window) {
        long now = System.currentTimeMillis();
        long end = now + window.toMillis();
        if (now - lastCleanup >= 60_000) {
            lastCleanup = now;
            entityManager.createQuery("DELETE FROM RateLimitWindow w WHERE w.endsAt <= :now AND w.id <> :id")
                    .setParameter("now", now).setParameter("id", id).executeUpdate();
        }
        // the update locks the row until the commit, so what is read next is this request's own count
        boolean counted = entityManager.createQuery(
                        "UPDATE RateLimitWindow w SET w.hits = w.hits + 1 WHERE w.id = :id AND w.endsAt > :now")
                .setParameter("id", id).setParameter("now", now).executeUpdate() > 0
                || entityManager.createQuery(
                        "UPDATE RateLimitWindow w SET w.hits = 1, w.endsAt = :end WHERE w.id = :id AND w.endsAt <= :now")
                .setParameter("id", id).setParameter("end", end).setParameter("now", now).executeUpdate() > 0;
        if (!counted) {
            entityManager.persist(new RateLimitWindow(id, 1, end));
            entityManager.flush();
            return new Hits(1, window);
        }
        RateLimitWindow current = entityManager.find(RateLimitWindow.class, id);
        return new Hits(current.hits(), Duration.ofMillis(Math.max(0, current.endsAt() - now)));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
