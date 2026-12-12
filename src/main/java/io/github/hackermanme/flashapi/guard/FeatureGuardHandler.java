package io.github.hackermanme.flashapi.guard;

import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.softdelete.SoftDeleteHandler;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.servlet.http.HttpServletRequest;

import java.util.ArrayList;
import java.util.List;

/**
 * Enforces record-count limits before CREATE operations.
 * Resolution priority: PlanLimitResolver bean > EntityMetadata.maxRecords > no limit.
 */
public class FeatureGuardHandler {

    private final EntityManager entityManager;
    private final PlanLimitResolver planLimitResolver;

    private final SoftDeleteHandler softDeleteHandler;

    public FeatureGuardHandler(EntityManager entityManager, PlanLimitResolver planLimitResolver,
                               SoftDeleteHandler softDeleteHandler) {
        this.entityManager = entityManager;
        this.softDeleteHandler = softDeleteHandler;
        this.planLimitResolver = planLimitResolver;
    }

    public void checkLimit(EntityMetadata meta, HttpServletRequest request) {
        long limit = resolveLimit(meta, request);
        if (limit <= 0) return;
        if (countRecords(meta) >= limit) {
            throw new RecordLimitExceededException(meta.entityName(), limit);
        }
    }

    public void checkLimit(EntityMetadata meta, HttpServletRequest request, int adding) {
        long limit = resolveLimit(meta, request);
        if (limit <= 0) return;
        if (countRecords(meta) + adding > limit) {
            throw new RecordLimitExceededException(meta.entityName(), limit);
        }
    }

    private long resolveLimit(EntityMetadata meta, HttpServletRequest request) {
        if (planLimitResolver != null) {
            long resolved = planLimitResolver.resolveLimit(meta.entityName(), request);
            if (resolved != -1) return resolved;
        }
        return meta.maxRecords() > 0 ? meta.maxRecords() : -1;
    }

    private long countRecords(EntityMetadata meta) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        var root = query.from(meta.resolvedEntityClass());
        query.select(cb.count(root));
        List<Predicate> predicates = new ArrayList<>();
        if (meta.isMultiTenant() && TenantContext.get() != null) {
            predicates.add(cb.equal(root.get(meta.tenantField()), TenantContext.get()));
        }
        if (meta.softDelete()) {
            predicates.add(softDeleteHandler.notDeleted(cb, root));
        }
        query.where(predicates.toArray(Predicate[]::new));
        return entityManager.createQuery(query).getSingleResult();
    }
}
