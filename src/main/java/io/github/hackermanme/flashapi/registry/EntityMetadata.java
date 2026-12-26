package io.github.hackermanme.flashapi.registry;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable metadata for a registered entity.
 * Built once at startup. All collections are pre-computed - no allocation at request time.
 */
public record EntityMetadata(
        Class<?> entityClass,
        String entityName,
        String path,
        String idFieldName,
        Class<?> idType,
        boolean softDelete,
        boolean auditEnabled,
        boolean auditTrackFields,
        boolean cacheEnabled,
        int cacheTtl,
        boolean rateLimitEnabled,
        int rateLimitRequests,
        int rateLimitWindow,
        String tenantField,
        String scopeField,
        String lookupFieldName,
        Class<?> lookupFieldType,
        Set<CrudOperation> allowedOperations,
        List<FieldMetadata> fields,
        Map<String, FieldMetadata> fieldsByName,
        List<FieldMetadata> creatableFields,
        List<FieldMetadata> updatableFields,
        List<FieldMetadata> visibleFields,
        List<FieldMetadata> exportableFields,
        FieldMetadata primaryKeyField,
        List<RelationMetadata> relations,
        Map<String, RelationMetadata> relationsByName,
        List<ManyToOneDescriptor> manyToOneDescriptors,
        Map<String, ManyToOneDescriptor> manyToOneByFkName,
        String ownerFieldName,
        java.lang.reflect.Field ownerJavaField,
        boolean ownerFieldIsRelation,
        String[] ownerAdminRoles,
        boolean ownerReads,
        String currentUserFieldName,
        java.lang.reflect.Field currentUserJavaField,
        boolean currentUserFieldIsRelation,
        Class<?> currentUserTargetEntity,
        Class<?> currentUserTargetIdType,
        boolean webhookEnabled,
        String[] webhookEvents,
        long maxRecords,
        boolean exportEnabled,
        boolean bulkEnabled,
        boolean websocketEnabled,
        boolean importable,
        Set<CrudOperation> agentOperations
) {
    public boolean isOperationAllowed(CrudOperation op) {
        return allowedOperations.contains(op);
    }

    public boolean hasRelations() {
        return relations != null && !relations.isEmpty();
    }

    public boolean isMultiTenant() {
        return tenantField != null;
    }

    /** Restoring is a write: pointless, and unwanted, on an entity without any. */
    public boolean isRestorable() {
        return softDelete && (isOperationAllowed(CrudOperation.UPDATE) || isOperationAllowed(CrudOperation.DELETE));
    }

    public boolean isScoped() {
        return scopeField != null;
    }

    /** Whether some users may see only part of the records: tenant, data scope or owner. */
    public boolean isPartitioned() {
        return isMultiTenant() || isScoped() || ownerReads;
    }

    public boolean hasCustomLookupField() {
        return lookupFieldName != null && !lookupFieldName.equals(idFieldName);
    }

    public boolean hasOwnerField() {
        return ownerFieldName != null && !ownerFieldName.isEmpty();
    }

    public boolean hasCurrentUserField() {
        return currentUserFieldName != null && !currentUserFieldName.isEmpty();
    }

    /**
     * Returns the entity class resolved through the current thread's context ClassLoader.
     * Necessary for Spring Boot DevTools compatibility: after a restart, the Restart ClassLoader
     * creates new Class instances, making stored references stale for JPA/Hibernate operations.
     */
    public Class<?> resolvedEntityClass() {
        return resolveClass(entityClass);
    }

    public static Class<?> resolveClass(Class<?> clazz) {
        ClassLoader contextCL = Thread.currentThread().getContextClassLoader();
        if (contextCL == null || clazz.getClassLoader() == contextCL) return clazz;
        try {
            return Class.forName(clazz.getName(), true, contextCL);
        } catch (ClassNotFoundException e) {
            return clazz;
        }
    }
}
