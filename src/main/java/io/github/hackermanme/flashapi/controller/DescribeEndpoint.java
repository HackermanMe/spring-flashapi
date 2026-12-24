package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.openapi.OpenApiGenerator;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.ManyToOneDescriptor;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.security.SecurityResult;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

import java.lang.reflect.Field;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The entities as the caller may use them, for an interface that builds itself. What the caller
 * cannot do is not there: an interface shows what the server would accept.
 */
public final class DescribeEndpoint {

    private static final List<CrudOperation> CRUD = List.of(CrudOperation.LIST, CrudOperation.READ,
            CrudOperation.CREATE, CrudOperation.UPDATE, CrudOperation.DELETE);

    /** Dates that are a moment in time, and need their zone. */
    private static final Set<Class<?>> ZONED = Set.of(Instant.class, OffsetDateTime.class, ZonedDateTime.class);

    private final List<EntityMetadata> entities;
    private final RequestGate gate;
    private final SecurityEvaluator security;
    private final boolean realtime;

    /** @param realtime whether clients can listen to the events */
    public DescribeEndpoint(List<EntityMetadata> entities, RequestGate gate, SecurityEvaluator security,
                            boolean realtime) {
        this.entities = entities;
        this.gate = gate;
        this.security = security;
        this.realtime = realtime;
    }

    public ResponseEntity<Map<String, Object>> describe(HttpServletRequest request) {
        List<Map<String, Object>> described = gate.ask(request, () -> {
            List<Map<String, Object>> all = new ArrayList<>();
            for (EntityMetadata meta : entities) {
                List<String> operations = operations(meta);
                if (operations.isEmpty()) continue;
                Map<String, Object> entity = new LinkedHashMap<>();
                entity.put("path", meta.path());
                entity.put("name", meta.entityName());
                entity.put("key", key(meta));
                entity.put("operations", operations);
                entity.put("fields", fields(meta, operations));
                all.add(entity);
            }
            return all;
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("data", described));
    }

    private static String key(EntityMetadata meta) {
        return meta.hasCustomLookupField() ? meta.lookupFieldName() : meta.idFieldName();
    }

    private boolean may(EntityMetadata meta, CrudOperation operation) {
        return security.evaluate(meta, operation) == SecurityResult.ALLOWED;
    }

    private List<String> operations(EntityMetadata meta) {
        List<String> allowed = new ArrayList<>();
        for (CrudOperation operation : CRUD) {
            if (meta.isOperationAllowed(operation) && may(meta, operation)) {
                allowed.add(operation.name().toLowerCase(Locale.ROOT));
            }
        }
        boolean writes = allowed.contains("create") || allowed.contains("update") || allowed.contains("delete");
        if (meta.isRestorable() && may(meta, CrudOperation.UPDATE)) allowed.add("restore");
        if (meta.auditEnabled() && may(meta, CrudOperation.READ)) allowed.add("history");
        if (meta.exportEnabled() && meta.isOperationAllowed(CrudOperation.LIST) && may(meta, CrudOperation.EXPORT)) {
            allowed.add("export");
        }
        if (meta.importable() && allowed.contains("create")) allowed.add("import");
        if (meta.bulkEnabled() && writes) allowed.add("bulk");
        if (realtime && meta.websocketEnabled() && may(meta, CrudOperation.READ)) allowed.add("realtime");
        return allowed;
    }

    private List<Map<String, Object>> fields(EntityMetadata meta, List<String> operations) {
        Map<String, Class<?>> creatable = operations.contains("create")
                ? McpTools.writable(meta, meta.creatableFields()) : Map.of();
        Map<String, Class<?>> updatable = operations.contains("update")
                ? McpTools.writable(meta, meta.updatableFields()) : Map.of();
        List<Map<String, Object>> fields = new ArrayList<>();
        for (FieldMetadata field : meta.fields()) {
            boolean create = creatable.containsKey(field.name());
            boolean update = updatable.containsKey(field.name());
            if (field.hidden() || !field.isVisibleInResponse() && !create && !update) continue;
            Map<String, Object> described = described(field.name(), OpenApiGenerator.fieldSchema(field),
                    field.isVisibleInResponse(), create, update,
                    create && McpTools.isRequired(meta, field));
            if (field.type() == String.class && (field.javaField().isAnnotationPresent(Lob.class)
                    || field.maxLength() != null && field.maxLength() > 255)) described.put("multiline", true);
            if (ZONED.contains(field.type())) described.put("zoned", true);
            fields.add(described);
        }
        for (ManyToOneDescriptor relation : meta.manyToOneDescriptors()) {
            String name = relation.fkFieldName();
            if (meta.fieldsByName().containsKey(name)
                    || !creatable.containsKey(name) && !updatable.containsKey(name)) continue;
            // the key is not in the answers: it is read with ?expand=
            Map<String, Object> described = described(name, OpenApiGenerator.typeSchema(relation.targetIdType()),
                    false, creatable.containsKey(name), updatable.containsKey(name),
                    creatable.containsKey(name) && isRequired(relation.relationField()));
            entities.stream().filter(target -> target.entityClass() == relation.targetEntity())
                    .filter(target -> target.isOperationAllowed(CrudOperation.LIST) && may(target, CrudOperation.LIST))
                    .findFirst().ifPresent(target -> described.put("relation", Map.of("path", target.path(),
                            "key", target.idFieldName(), "expand", relation.relationField().getName())));
            fields.add(described);
        }
        return fields;
    }

    private static Map<String, Object> described(String name, Map<String, Object> schema, boolean read,
                                                 boolean create, boolean update, boolean required) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", name);
        field.putAll(schema);
        field.put("read", read);
        field.put("create", create);
        field.put("update", update);
        field.put("required", required);
        return field;
    }

    private static boolean isRequired(Field relation) {
        ManyToOne many = relation.getAnnotation(ManyToOne.class);
        OneToOne one = relation.getAnnotation(OneToOne.class);
        JoinColumn column = relation.getAnnotation(JoinColumn.class);
        return many != null && !many.optional() || one != null && !one.optional() || column != null && !column.nullable();
    }
}
