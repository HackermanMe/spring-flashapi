package io.github.hackermanme.flashapi.tenant;

import io.github.hackermanme.flashapi.registry.EntityFields;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.support.DefaultConversionService;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Keeps each request inside its data partition: the tenant, then the data scope within it.
 * Filters queries, fills in new records and verifies existing ones.
 */
public final class TenantHandler {

    public Predicate tenantPredicate(CriteriaBuilder cb, Root<?> root, EntityMetadata meta) {
        String tenantField = meta.tenantField();
        String currentTenant = TenantContext.get();
        Predicate tenant = tenantField == null || currentTenant == null
                ? null : cb.equal(root.get(tenantField), currentTenant);
        Predicate scope = scopePredicate(cb, root, meta);
        if (tenant == null) return scope;
        return scope == null ? tenant : cb.and(tenant, scope);
    }

    public Predicate scopePredicate(CriteriaBuilder cb, From<?, ?> from, EntityMetadata meta) {
        Scopes scopes = ScopeContext.get();
        if (meta.scopeField() == null || scopes == null || scopes.unrestricted()) return null;
        Path<Object> path = from.get(meta.scopeField());
        List<Object> values = scopes.values().stream()
                .map(value -> convert(value, path.getJavaType()))
                .filter(Objects::nonNull)
                .toList();
        return values.isEmpty() ? cb.disjunction() : path.in(values);
    }

    public void injectTenant(EntityMetadata meta, Map<String, Object> data) {
        String tenantField = meta.tenantField();
        String currentTenant = TenantContext.get();
        if (tenantField != null && currentTenant != null) {
            data.put(tenantField, currentTenant);
        }

        String scopeField = meta.scopeField();
        Scopes scopes = ScopeContext.get();
        if (scopeField == null || scopes == null) return;
        if (data.get(scopeField) == null && !scopes.unrestricted() && scopes.values().size() == 1) {
            data.put(scopeField, scopes.values().iterator().next());
        }
        requireInScope(scopeField, scopes, data.get(scopeField));
    }

    /** An update may not move a record to a scope the user has no access to. */
    public void checkScopeChange(EntityMetadata meta, Map<String, Object> data) {
        String scopeField = meta.scopeField();
        Scopes scopes = ScopeContext.get();
        if (scopeField == null || scopes == null || !data.containsKey(scopeField)) return;
        requireInScope(scopeField, scopes, data.get(scopeField));
    }

    public boolean belongsToCurrentTenant(EntityMetadata meta, Object entity) {
        String currentTenant = TenantContext.get();
        if (meta.tenantField() != null && currentTenant != null
                && !currentTenant.equals(fieldValue(entity, meta.tenantField()))) {
            return false;
        }
        Scopes scopes = ScopeContext.get();
        return meta.scopeField() == null || scopes == null || scopes.allows(fieldValue(entity, meta.scopeField()));
    }

    private static void requireInScope(String field, Scopes scopes, Object value) {
        if (!scopes.allows(value)) {
            throw new FlashApiException(ErrorCode.OUTSIDE_SCOPE, field);
        }
    }

    private static Object convert(String value, Class<?> type) {
        try {
            return DefaultConversionService.getSharedInstance().convert(value, type);
        } catch (ConversionException e) {
            return null;
        }
    }

    private static Object fieldValue(Object entity, String name) {
        // a lazy proxy has its own empty fields: read from the real instance
        Object real = org.hibernate.Hibernate.unproxy(entity);
        for (Class<?> type = real.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getName().equals(name)) {
                    try {
                        field.setAccessible(true);
                        return EntityFields.read(field, real);
                    } catch (IllegalAccessException e) {
                        return null;
                    }
                }
            }
        }
        return null;
    }
}
