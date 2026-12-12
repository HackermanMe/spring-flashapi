package com.example.hardening;

import com.example.hardening.Fixtures.Ledger;
import io.github.hackermanme.flashapi.service.FlashCrudOperations;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Custom service with its own rules: no negative amount, "internal" rows are never listed. */
@Service
@Transactional
public class LedgerService implements FlashCrudOperations<Ledger, Long> {

    static volatile CountDownLatch gate = new CountDownLatch(0);

    private final EntityManager entityManager;

    LedgerService(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public Page<Ledger> list(Pageable pageable, Map<String, String> filters) {
        List<Ledger> rows = entityManager
                .createQuery("SELECT l FROM Ledger l WHERE l.memo IS NULL OR l.memo <> 'internal'", Ledger.class)
                .setFirstResult((int) pageable.getOffset())
                .setMaxResults(pageable.getPageSize())
                .getResultList();
        return new PageImpl<>(rows, pageable, rows.size());
    }

    @Override
    public Optional<Ledger> findById(Long id) {
        return Optional.ofNullable(entityManager.find(Ledger.class, id));
    }

    @Override
    public Ledger create(Map<String, Object> data) {
        Ledger ledger = new Ledger();
        ledger.memo = (String) data.get("memo");
        ledger.amount = (Integer) data.get("amount");
        if (ledger.amount != null && ledger.amount < 0 && !"refund".equals(ledger.memo)) {
            throw new IllegalArgumentException("negative amount");
        }
        if ("slow".equals(ledger.memo)) {
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        entityManager.persist(ledger);
        return ledger;
    }

    @Override
    public Optional<Ledger> update(Long id, Map<String, Object> data) {
        return findById(id);
    }

    @Override
    public boolean delete(Long id) {
        return false;
    }
}
