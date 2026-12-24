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
 * Keeps each request inside its data partition: the tenant, then the data scope and the owner within it.
 * Filters queries, fills in new records and verifies existing ones.
 */
public final class TenantHandler {

    public Predicate tenantPredicate(CriteriaBuilder cb, Root<?> root, EntityMetadata meta) {
        String tenantField = meta.tenantField();
        String currentTenant = TenantContext.get();
        Predicate tenant = tenantField == null || currentTenant == null
                ? null : cb.equal(root.get(tenantField), currentTenant);
        Predicate scope = visiblePredicate(cb, root, meta);
        if (tenant == null) return scope;
        return scope == null ? tenant : cb.and(tenant, scope);
    }

    /** The data scope and the owner, null when the caller sees everything. */
    public Predicate visiblePredicate(CriteriaBuilder cb, From<?, ?> from, EntityMetadata meta) {
        Predicate scope = scopePredicate(cb, from, meta);
        if (!restrictedToOwner(meta, OwnerContext.get())) return scope;
        Predicate owner = ownerPredicate(cb, from, meta, OwnerContext.get().identifier());
        return scope == null ? owner : cb.and(scope, owner);
    }

    /** Whether this reader only sees their own records. */
    public static boolean restrictedToOwner(EntityMetadata meta, OwnerContext.Reader reader) {
        return meta.ownerReads() && reader != null && !reader.holdsOneOf(meta.ownerAdminRoles());
    }

    private static Predicate ownerPredicate(CriteriaBuilder cb, From<?, ?> from, EntityMetadata meta, String reader) {
        Path<Object> path = from.get(meta.ownerFieldName());
        if (meta.ownerFieldIsRelation()) path = path.get(idAttribute(meta.ownerJavaField().getType()));
        Object identifier = reader == null ? null : convert(reader, path.getJavaType());
        return identifier == null ? cb.disjunction() : cb.equal(path, identifier);
    }

    private static String idAttribute(Class<?> entity) {
        for (Class<?> type = entity; type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.isAnnotationPresent(jakarta.persistence.Id.class)) return field.getName();
            }
        }
        throw new IllegalStateException("FlashAPI: " + entity.getName() + " has no @Id attribute");
    }

    /** The identifier of the owner of a record, null when it has none. Never loads the owner. */
    public Object ownerOf(EntityMetadata meta, Object entity) {
        Object owner = fieldValue(entity, meta.ownerFieldName());
        if (owner == null || !meta.ownerFieldIsRelation()) return owner;
        if (owner instanceof org.hibernate.proxy.HibernateProxy proxy) {
            return proxy.getHibernateLazyInitializer().getIdentifier();
        }
        return fieldValue(owner, idAttribute(owner.getClass()));
    }

    private Predicate scopePredicate(CriteriaBuilder cb, From<?, ?> from, EntityMetadata meta) {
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
        OwnerContext.Reader reader = OwnerContext.get();
        if (restrictedToOwner(meta, reader)) {
            Object owner = ownerOf(meta, entity);
            if (owner == null || !owner.toString().equals(reader.identifier())) return false;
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
