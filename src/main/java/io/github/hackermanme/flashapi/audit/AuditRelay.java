package io.github.hackermanme.flashapi.audit;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Follows the audit table: seals the new entries, then hands them to the {@link AuditSink}. Entries are
 * written with the change they describe, so what is committed is always delivered in the end. Every
 * instance runs one: they take turns by locking the entries they work on.
 */
public final class AuditRelay implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AuditRelay.class);
    private static final int BATCH = 200;
    private static final int PERIOD_SECONDS = 5;
    private static final int MAX_SKIPPED = 60;

    private static final String UNSEALED = "a.sealNumber IS NULL";
    private static final String UNDELIVERED = "a.delivered = false";

    private final EntityManager entityManager;
    private final TransactionTemplate transaction;
    private final AuditChain chain;
    private final AuditSink sink;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("flashapi-audit").factory());

    private int failures;
    private int skipped;

    /**
     * @param chain null when entries are not sealed
     * @param sink  null when they stay in the table
     */
    public AuditRelay(EntityManager entityManager, TransactionTemplate transaction, AuditChain chain, AuditSink sink) {
        this.entityManager = entityManager;
        this.transaction = transaction;
        this.chain = chain;
        this.sink = sink;
        if (chain != null || sink != null) {
            timer.scheduleWithFixedDelay(this::tick, PERIOD_SECONDS, PERIOD_SECONDS, TimeUnit.SECONDS);
        }
    }

    /** Handles everything that is waiting. Throws when the sink fails: nothing is lost, the next call starts again. */
    public void relay() {
        if (chain != null) drain(UNSEALED, "a.id", chain::seal);
        if (sink != null) {
            // once sealed, so that the copy carries its seal
            String ready = chain == null ? UNDELIVERED : UNDELIVERED + " AND a.sealNumber IS NOT NULL";
            drain(ready, chain == null ? "a.id" : "a.sealNumber", this::deliver);
        }
    }

    private void drain(String condition, String order, Consumer<List<AuditEntry>> work) {
        boolean more = true;
        while (more) {
            more = Boolean.TRUE.equals(transaction.execute(status -> {
                List<Long> ids = entityManager.createQuery(
                                "SELECT a.id FROM AuditEntry a WHERE " + condition + " ORDER BY " + order, Long.class)
                        .setMaxResults(BATCH).getResultList();
                if (ids.isEmpty()) return false;
                // the condition again: another instance may have handled them before we got the lock
                List<AuditEntry> entries = entityManager.createQuery("SELECT a FROM AuditEntry a WHERE a.id IN :ids AND "
                                + condition + " ORDER BY " + order, AuditEntry.class)
                        .setParameter("ids", ids).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
                if (!entries.isEmpty()) work.accept(entries);
                return ids.size() == BATCH;
            }));
        }
    }

    private void deliver(List<AuditEntry> entries) {
        try {
            sink.send(List.copyOf(entries));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("FlashAPI: audit delivery interrupted", e);
        } catch (Exception e) {
            throw new IllegalStateException("FlashAPI: the audit sink refused " + entries.size() + " entries", e);
        }
        entries.forEach(AuditEntry::markDelivered);
    }

    private void tick() {
        // after n failures in a row, waits 2^n periods, five minutes at most
        if (skipped < Math.min(1 << Math.min(failures, 6), MAX_SKIPPED) - 1) {
            skipped++;
            return;
        }
        skipped = 0;
        try {
            relay();
            if (failures > 0) log.info("FlashAPI: audit entries are delivered again");
            failures = 0;
        } catch (Exception e) {
            if (timer.isShutdown()) return;
            failures++;
            log.warn("FlashAPI: audit entries are waiting in the table, will retry", e);
        }
    }

    @Override
    public void close() {
        timer.shutdownNow();
        try {
            timer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
