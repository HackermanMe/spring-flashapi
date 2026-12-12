package io.github.hackermanme.flashapi.audit;

import io.github.hackermanme.flashapi.observability.Correlation;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Records audit trail for entity operations.
 * Runs in the same transaction as the CRUD operation (REQUIRED propagation).
 * User resolution: Spring Security if available, "anonymous" otherwise.
 */
public class AuditService {

    private final EntityManager entityManager;
    private final boolean enabled;
    private final boolean toDeliver;

    public AuditService(EntityManager entityManager) {
        this(entityManager, true);
    }

    public AuditService(EntityManager entityManager, boolean enabled) {
        this(entityManager, enabled, false);
    }

    /** @param toDeliver whether an {@link AuditSink} is waiting for the entries */
    public AuditService(EntityManager entityManager, boolean enabled, boolean toDeliver) {
        this.entityManager = entityManager;
        this.enabled = enabled;
        this.toDeliver = toDeliver;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void logCreate(EntityMetadata meta, Object entity) {
        if (isAudited(meta)) entityManager.persist(entry(meta, entity, AuditAction.CREATE).build());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void logUpdate(EntityMetadata meta, Object before, Object after) {
        if (!isAudited(meta)) return;
        if (meta.auditTrackFields()) {
            diffFields(meta, before, after).forEach(entityManager::persist);
        } else {
            entityManager.persist(entry(meta, after, AuditAction.UPDATE).build());
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void logDelete(EntityMetadata meta, Object entity) {
        if (isAudited(meta)) entityManager.persist(entry(meta, entity, AuditAction.DELETE).build());
    }

    /** A restore is an UPDATE of the soft-delete attribute, so the audit table needs no new action. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void logRestore(EntityMetadata meta, Object entity, String attribute, Object deletedAt) {
        if (!isAudited(meta)) return;
        entityManager.persist(entry(meta, entity, AuditAction.UPDATE)
                .field(attribute)
                .oldValue(deletedAt != null ? deletedAt.toString() : null)
                .build());
    }

    private boolean isAudited(EntityMetadata meta) {
        return enabled && meta.auditEnabled();
    }

    /** Who, what, when and from where; the caller adds the change itself. */
    private AuditEntry.Builder entry(EntityMetadata meta, Object entity, AuditAction action) {
        AuditEntry.Builder entry = AuditEntry.builder()
                .entityType(meta.entityName())
                .entityId(extractId(meta, entity))
                .action(action)
                .performedBy(currentUser())
                .timestamp(Instant.now())
                .tenantId(TenantContext.get())
                .correlationId(Correlation.current())
                .toDeliver(toDeliver);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            String userAgent = attributes.getRequest().getHeader("User-Agent");
            entry.ip(attributes.getRequest().getRemoteAddr())
                    .userAgent(userAgent == null || userAgent.length() <= 255 ? userAgent : userAgent.substring(0, 255));
        }
        return entry;
    }

    public List<AuditEntry> getHistory(String entityType, String entityId) {
        return entityManager.createQuery(
                        "SELECT a FROM AuditEntry a WHERE a.entityType = :type AND a.entityId = :id ORDER BY a.timestamp DESC",
                        AuditEntry.class)
                .setParameter("type", entityType)
                .setParameter("id", entityId)
                .getResultList();
    }

    private List<AuditEntry> diffFields(EntityMetadata meta, Object before, Object after) {
        List<AuditEntry> entries = new ArrayList<>();
        // one instant for all the fields: the history groups them by it
        Instant now = Instant.now();
        for (FieldMetadata field : meta.visibleFields()) {
            try {
                Object oldVal = field.javaField().get(before);
                Object newVal = field.javaField().get(after);
                if (!Objects.equals(oldVal, newVal)) {
                    entries.add(entry(meta, after, AuditAction.UPDATE)
                            .field(field.name())
                            .oldValue(oldVal != null ? oldVal.toString() : null)
                            .newValue(newVal != null ? newVal.toString() : null)
                            .timestamp(now)
                            .build());
                }
            } catch (IllegalAccessException ignored) {}
        }
        return entries;
    }

    private String extractId(EntityMetadata meta, Object entity) {
        try {
            Object id = meta.primaryKeyField().javaField().get(entity);
            return id != null ? id.toString() : "null";
        } catch (IllegalAccessException e) {
            return "unknown";
        }
    }

    private String currentUser() {
        try {
            Class<?> holderClass = Class.forName("org.springframework.security.core.context.SecurityContextHolder");
            Object ctx = holderClass.getMethod("getContext").invoke(null);
            Object auth = ctx.getClass().getMethod("getAuthentication").invoke(ctx);
            if (auth != null) {
                boolean authenticated = (boolean) auth.getClass().getMethod("isAuthenticated").invoke(auth);
                Object principal = auth.getClass().getMethod("getPrincipal").invoke(auth);
                if (authenticated && !"anonymousUser".equals(principal)) {
                    return (String) auth.getClass().getMethod("getName").invoke(auth);
                }
            }
        } catch (Exception ignored) {
        }
        return "anonymous";
    }
}
