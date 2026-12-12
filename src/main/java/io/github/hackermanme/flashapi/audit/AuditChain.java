package io.github.hackermanme.flashapi.audit;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/**
 * Seals each entry with an HMAC that covers its content and the seal before it. Without the secret,
 * nobody can change, remove or insert an entry and make the following seals match again.
 */
public final class AuditChain {

    private static final int PAGE = 1000;

    /** Keep it out of the database: entries deleted at the end of the chain leave no other trace. */
    public record Head(long number, String hash) {}

    /**
     * @param first    oldest seal found, 1 unless old entries were archived; null when nothing is sealed
     * @param brokenAt first seal that does not match, null when the chain is valid
     * @param unsealed entries still waiting for their seal
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Report(boolean valid, long checked, Long first, Head head, Long brokenAt, long unsealed) {}

    private final EntityManager entityManager;
    private final TransactionTemplate transaction;
    private final SecretKeySpec key;

    public AuditChain(EntityManager entityManager, TransactionTemplate transaction, String secret) {
        this.entityManager = entityManager;
        this.transaction = transaction;
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    /** Call with the entries locked: two instances must not extend the chain at the same time. */
    void seal(List<AuditEntry> entries) {
        AuditEntry last = entityManager.createQuery(
                        "SELECT a FROM AuditEntry a WHERE a.sealNumber IS NOT NULL ORDER BY a.sealNumber DESC",
                        AuditEntry.class)
                .setMaxResults(1).getResultStream().findFirst().orElse(null);
        long number = last == null ? 0 : last.getSealNumber();
        String previous = last == null ? null : last.getHash();
        for (AuditEntry entry : entries) {
            number++;
            String hash = hash(entry, number, previous);
            entry.seal(number, previous, hash);
            previous = hash;
        }
    }

    public Report verify() {
        long checked = 0;
        Long first = null;
        Head head = null;
        while (true) {
            long after = head == null ? 0 : head.number();
            List<AuditEntry> page = transaction.execute(status -> entityManager.createQuery(
                            "SELECT a FROM AuditEntry a WHERE a.sealNumber > :after ORDER BY a.sealNumber",
                            AuditEntry.class)
                    .setParameter("after", after).setMaxResults(PAGE).getResultList());
            for (AuditEntry entry : page) {
                long number = entry.getSealNumber();
                if (first == null) first = number;
                boolean follows = head == null || number == head.number() + 1 && head.hash().equals(entry.getPreviousHash());
                // the very first seal has nothing before it, any other one does
                boolean startsWell = (number == 1) == (entry.getPreviousHash() == null);
                if (!follows || !startsWell || !matches(entry)) {
                    return new Report(false, checked, first, head, number, unsealed());
                }
                head = new Head(number, entry.getHash());
                checked++;
            }
            if (page.size() < PAGE) return new Report(true, checked, first, head, null, unsealed());
        }
    }

    private boolean matches(AuditEntry entry) {
        return entry.getHash() != null && MessageDigest.isEqual(
                hash(entry, entry.getSealNumber(), entry.getPreviousHash()).getBytes(StandardCharsets.US_ASCII),
                entry.getHash().getBytes(StandardCharsets.US_ASCII));
    }

    private long unsealed() {
        return transaction.execute(status -> entityManager.createQuery(
                "SELECT COUNT(a) FROM AuditEntry a WHERE a.sealNumber IS NULL", Long.class).getSingleResult());
    }

    private String hash(AuditEntry entry, long number, String previous) {
        var content = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(content)) {
            out.writeLong(number);
            out.writeLong(entry.getId());
            for (Object value : new Object[]{previous, entry.getEntityType(), entry.getEntityId(), entry.getAction(),
                    entry.getField(), entry.getOldValue(), entry.getNewValue(), entry.getPerformedBy(),
                    entry.getTimestamp(), entry.getTenantId(), entry.getCorrelationId(), entry.getIp(),
                    entry.getUserAgent()}) {
                // lengths keep "ab"+"c" apart from "a"+"bc", and -1 keeps null apart from empty
                byte[] bytes = value == null ? null : value.toString().getBytes(StandardCharsets.UTF_8);
                out.writeInt(bytes == null ? -1 : bytes.length);
                if (bytes != null) out.write(bytes);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(content.toByteArray()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
