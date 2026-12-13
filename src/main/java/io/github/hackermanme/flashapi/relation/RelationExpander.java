package io.github.hackermanme.flashapi.relation;

import io.github.hackermanme.flashapi.registry.EntityFields;
import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashWriteOnly;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.RelationMetadata;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.security.SecurityResult;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.tenant.TenantHandler;
import org.hibernate.Hibernate;

import java.lang.reflect.Field;
import java.util.*;

public final class RelationExpander {

    private final int maxDepth;
    private volatile Map<Class<?>, EntityMetadata> metadataRegistry = Map.of();

    private final SecurityEvaluator securityEvaluator;
    private final TenantHandler tenantHandler;

    public RelationExpander(int maxDepth, SecurityEvaluator securityEvaluator, TenantHandler tenantHandler) {
        this.maxDepth = maxDepth;
        this.securityEvaluator = securityEvaluator;
        this.tenantHandler = tenantHandler;
    }

    /** Filtering on a related entity's fields reveals them, so it needs the same rights as listing it. */
    public boolean canFilter(EntityMetadata meta, String filterKey) {
        String[] parts = filterKey.split("\\.");
        if (parts.length < 2 || "id".equals(parts[1])) return true;
        RelationMetadata rel = meta.relationsByName().get(parts[0]);
        return rel == null || canAccess(metadataRegistry.get(rel.targetEntity()), CrudOperation.LIST);
    }

    private boolean canAccess(EntityMetadata target, CrudOperation operation) {
        return target == null || securityEvaluator.evaluate(target, operation) == SecurityResult.ALLOWED;
    }

    private boolean inCurrentTenant(EntityMetadata target, Object item) {
        if (target == null || !target.isPartitioned()) return true;
        if (target.isMultiTenant() && TenantContext.get() == null) return false;
        return tenantHandler.belongsToCurrentTenant(target, item);
    }

    public void setMetadataRegistry(List<EntityMetadata> entities) {
        Map<Class<?>, EntityMetadata> map = new HashMap<>();
        for (EntityMetadata meta : entities) {
            map.put(meta.entityClass(), meta);
        }
        this.metadataRegistry = Collections.unmodifiableMap(map);
    }

    public Map<String, Object> serialize(EntityMetadata meta, Object entity, Set<String> expandFields) {
        return serializeWithDepth(meta, entity, expandFields, 0);
    }

    private Map<String, Object> serializeWithDepth(EntityMetadata meta, Object entity,
                                                    Set<String> expandFields, int depth) {
        Map<String, Object> map = new LinkedHashMap<>();

        for (FieldMetadata field : meta.visibleFields()) {
            try {
                map.put(field.name(), EntityFields.read(field.javaField(), entity));
            } catch (IllegalAccessException e) {
                map.put(field.name(), null);
            }
        }

        if (expandFields == null || expandFields.isEmpty() || depth >= maxDepth) {
            return map;
        }

        for (String expand : expandFields) {
            RelationMetadata rel = meta.relationsByName().get(expand);
            if (rel == null || rel.javaField().isAnnotationPresent(FlashHidden.class)
                    || rel.javaField().isAnnotationPresent(FlashWriteOnly.class)) continue;

            EntityMetadata target = metadataRegistry.get(rel.targetEntity());
            boolean many = rel.type() == RelationMetadata.RelationType.ONE_TO_MANY
                    || rel.type() == RelationMetadata.RelationType.MANY_TO_MANY;
            if (!canAccess(target, many ? CrudOperation.LIST : CrudOperation.READ)) continue;

            try {
                Object related = EntityFields.read(rel.javaField(), entity);
                if (related == null) {
                    map.put(expand, null);
                } else if (related instanceof Collection<?> collection) {
                    map.put(expand, serializeCollection(rel.targetEntity(),
                            collection.stream().filter(item -> inCurrentTenant(target, item)).toList()));
                } else {
                    Object real = Hibernate.unproxy(related);
                    map.put(expand, inCurrentTenant(target, real) ? serializeRelatedEntity(real) : null);
                }
            } catch (IllegalAccessException e) {
                map.put(expand, null);
            }
        }

        return map;
    }

    private List<Map<String, Object>> serializeCollection(Class<?> targetClass, Collection<?> collection) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object item : collection) {
            list.add(serializeRelatedEntity(Hibernate.unproxy(item)));
        }
        return list;
    }

    private Map<String, Object> serializeRelatedEntity(Object entity) {
        EntityMetadata knownMeta = metadataRegistry.get(entity.getClass());
        if (knownMeta != null) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (FieldMetadata field : knownMeta.visibleFields()) {
                try {
                    map.put(field.name(), EntityFields.read(field.javaField(), entity));
                } catch (IllegalAccessException e) {
                    map.put(field.name(), null);
                }
            }
            return map;
        }

        Map<String, Object> map = new LinkedHashMap<>();
        for (Field field : collectVisibleFields(entity.getClass())) {
            try {
                field.setAccessible(true);
                if (isRelationField(field)) continue;
                if (field.isAnnotationPresent(FlashHidden.class)) continue;
                if (field.isAnnotationPresent(FlashWriteOnly.class)) continue;
                map.put(field.getName(), EntityFields.read(field, entity));
            } catch (IllegalAccessException e) {
                map.put(field.getName(), null);
            }
        }
        return map;
    }

    private List<Field> collectVisibleFields(Class<?> clazz) {
        List<Field> fields = new ArrayList<>();
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Field f : current.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                if (java.lang.reflect.Modifier.isTransient(f.getModifiers())) continue;
                fields.add(f);
            }
            current = current.getSuperclass();
        }
        return fields;
    }

    private boolean isRelationField(Field field) {
        return field.isAnnotationPresent(jakarta.persistence.ManyToOne.class)
                || field.isAnnotationPresent(jakarta.persistence.OneToMany.class)
                || field.isAnnotationPresent(jakarta.persistence.OneToOne.class)
                || field.isAnnotationPresent(jakarta.persistence.ManyToMany.class);
    }
}
