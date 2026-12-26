package io.github.hackermanme.flashapi.openapi;

import io.github.hackermanme.flashapi.dataimport.ImportDataset;
import io.github.hackermanme.flashapi.export.ExportDataset;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.autoconfigure.FlashProperties;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.ManyToOneDescriptor;
import io.github.hackermanme.flashapi.service.GenericCrudService;
import io.github.hackermanme.flashapi.service.StatsPlan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.Predicate;

public final class OpenApiGenerator {

    private final FlashProperties properties;
    private final List<EntityMetadata> entities;
    private final List<ControllerEndpoint> controllerEndpoints;
    private final Extras extras;

    /** The endpoints that do not belong to an entity, and the entities that give their figures. */
    public record Extras(List<ExportDataset<?>> exports, List<ImportDataset> imports, boolean exportJobs,
                         boolean auditVerification, Predicate<EntityMetadata> stats) {
        static final Extras NONE = new Extras(List.of(), List.of(), false, false, entity -> false);
    }

    public OpenApiGenerator(FlashProperties properties, List<EntityMetadata> entities) {
        this(properties, entities, List.of());
    }

    public OpenApiGenerator(FlashProperties properties, List<EntityMetadata> entities,
                            List<ControllerEndpoint> controllerEndpoints) {
        this(properties, entities, controllerEndpoints, Extras.NONE);
    }

    public OpenApiGenerator(FlashProperties properties, List<EntityMetadata> entities,
                            List<ControllerEndpoint> controllerEndpoints, Extras extras) {
        this.extras = extras;
        this.properties = properties;
        this.entities = entities;
        this.controllerEndpoints = controllerEndpoints;
    }

    public Map<String, Object> generate() {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("openapi", "3.0.3");
        spec.put("info", buildInfo());

        Map<String, Object> paths = buildPaths();
        addExtras(paths);
        Map<String, Object> schemas = buildSchemas();
        schemas.put("Problem", buildProblemSchema());
        documentErrors(paths);

        if (!controllerEndpoints.isEmpty()) {
            mergeControllerPaths(paths, schemas);
        }

        spec.put("paths", paths);
        spec.put("x-flashapi", Map.of("entities", describeEntities()));
        spec.put("components", Map.of("schemas", schemas, "responses", Map.of("Problem", Map.of(
                "description", "The request is refused (RFC 9457)",
                "content", Map.of("application/problem+json", Map.of("schema", ref("Problem")))))));

        if (!controllerEndpoints.isEmpty()) {
            spec.put("tags", buildTags());
        }

        validateUniqueOperationIds(spec);

        return spec;
    }

    @SuppressWarnings("unchecked")
    private void validateUniqueOperationIds(Map<String, Object> spec) {
        Map<String, String> seen = new LinkedHashMap<>();
        Map<String, Object> paths = (Map<String, Object>) spec.get("paths");
        if (paths == null) return;

        for (Map.Entry<String, Object> pathEntry : paths.entrySet()) {
            String path = pathEntry.getKey();
            Map<String, Object> methods = (Map<String, Object>) pathEntry.getValue();
            for (Map.Entry<String, Object> methodEntry : methods.entrySet()) {
                String httpMethod = methodEntry.getKey();
                Object value = methodEntry.getValue();
                if (!(value instanceof Map<?, ?> operation)) continue;
                Object opId = operation.get("operationId");
                if (opId == null) continue;

                String operationId = opId.toString();
                String location = httpMethod.toUpperCase() + " " + path;
                String previous = seen.put(operationId, location);

                if (previous != null) {
                    throw new IllegalStateException(
                            "FlashAPI: duplicate operationId '" + operationId + "' detected in OpenAPI spec. " +
                            "Conflicts: [" + previous + "] and [" + location + "]. " +
                            "Fix: rename one of the Java methods, or annotate it with " +
                            "@Operation(operationId = \"uniqueName\") from io.swagger.v3.oas.annotations.");
                }
            }
        }
    }

    private void mergeControllerPaths(Map<String, Object> paths, Map<String, Object> schemas) {
        for (ControllerEndpoint endpoint : controllerEndpoints) {
            String path = endpoint.path();
            @SuppressWarnings("unchecked")
            Map<String, Object> pathItem = (Map<String, Object>) paths.computeIfAbsent(path, k -> new LinkedHashMap<>());
            pathItem.put(endpoint.httpMethod(), buildControllerOperation(endpoint, schemas));
        }
    }

    private Map<String, Object> buildControllerOperation(ControllerEndpoint endpoint, Map<String, Object> schemas) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("summary", endpoint.summary());
        op.put("operationId", endpoint.operationId());
        op.put("tags", List.of(endpoint.tag()));

        if (!endpoint.parameters().isEmpty()) {
            List<Map<String, Object>> params = new ArrayList<>();
            for (ControllerEndpoint.EndpointParameter p : endpoint.parameters()) {
                Map<String, Object> param = new LinkedHashMap<>();
                param.put("name", p.name());
                param.put("in", p.in());
                param.put("required", p.required());
                param.put("schema", Map.of("type", mapJavaType(p.type())));
                if (p.defaultValue() != null) {
                    param.put("example", p.defaultValue());
                }
                params.add(param);
            }
            op.put("parameters", params);
        }

        if (endpoint.requestBodyType() != null) {
            String schemaName = endpoint.requestBodyType().getSimpleName();
            schemas.computeIfAbsent(schemaName, k -> buildDtoSchema(endpoint.requestBodyType()));
            op.put("requestBody", Map.of(
                    "required", true,
                    "content", jsonContent(ref(schemaName))
            ));
        }

        Map<String, Object> responses = new LinkedHashMap<>();
        if (endpoint.returnType() != null) {
            String returnSchemaName = endpoint.returnType().getSimpleName();
            schemas.computeIfAbsent(returnSchemaName, k -> buildDtoSchema(endpoint.returnType()));
            responses.put("200", Map.of(
                    "description", "Success",
                    "content", jsonContent(ref(returnSchemaName))
            ));
        } else {
            responses.put("200", Map.of("description", "Success"));
        }
        if (endpoint.flashRoute()) responses.put("default", Map.of("$ref", "#/components/responses/Problem"));
        op.put("responses", responses);

        return op;
    }

    private Map<String, Object> buildDtoSchema(Class<?> dtoClass) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> props = new LinkedHashMap<>();

        Set<String> shown = entities.stream().filter(e -> e.entityClass() == dtoClass).findFirst()
                .map(e -> e.visibleFields().stream().map(FieldMetadata::name).collect(java.util.stream.Collectors.toSet())).orElse(null);
        for (java.lang.reflect.Field field : getAllFields(dtoClass)) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            if (field.isSynthetic()) continue;
            if (shown != null && !shown.contains(field.getName())) continue; // hidden attributes stay out of the document
            Map<String, Object> fieldSchema = new LinkedHashMap<>();
            fieldSchema.put("type", mapJavaType(field.getType()));
            String format = mapJavaFormat(field.getType());
            if (format != null) fieldSchema.put("format", format);
            if (field.getType().isEnum()) {
                List<String> values = new ArrayList<>();
                for (Object c : field.getType().getEnumConstants()) {
                    values.add(((Enum<?>) c).name());
                }
                fieldSchema.put("enum", values);
            }
            if (field.getType() == List.class || field.getType() == Set.class || field.getType() == Collection.class) {
                fieldSchema.put("type", "array");
                java.lang.reflect.Type generic = field.getGenericType();
                if (generic instanceof java.lang.reflect.ParameterizedType pt) {
                    java.lang.reflect.Type[] args = pt.getActualTypeArguments();
                    if (args.length > 0 && args[0] instanceof Class<?> itemClass) {
                        fieldSchema.put("items", Map.of("type", mapJavaType(itemClass)));
                    } else {
                        fieldSchema.put("items", Map.of("type", "string"));
                    }
                } else {
                    fieldSchema.put("items", Map.of("type", "string"));
                }
            }
            props.put(field.getName(), fieldSchema);
        }

        schema.put("properties", props);
        return schema;
    }

    private List<java.lang.reflect.Field> getAllFields(Class<?> cls) {
        List<java.lang.reflect.Field> fields = new ArrayList<>();
        Class<?> current = cls;
        while (current != null && current != Object.class) {
            fields.addAll(Arrays.asList(current.getDeclaredFields()));
            current = current.getSuperclass();
        }
        return fields;
    }

    private List<Map<String, Object>> buildTags() {
        Set<String> tags = new LinkedHashSet<>();
        for (EntityMetadata meta : entities) {
            tags.add(meta.entityName());
        }
        for (ControllerEndpoint endpoint : controllerEndpoints) {
            tags.add(endpoint.tag());
        }
        List<Map<String, Object>> tagList = new ArrayList<>();
        for (String tag : tags) {
            tagList.add(Map.of("name", tag));
        }
        return tagList;
    }

    /** Every generated operation fails the same way. */
    @SuppressWarnings("unchecked")
    private void documentErrors(Map<String, Object> paths) {
        paths.replaceAll((path, item) -> {
            Map<String, Object> operations = new LinkedHashMap<>((Map<String, Object>) item);
            operations.replaceAll((method, value) -> {
                Map<String, Object> operation = new LinkedHashMap<>((Map<String, Object>) value);
                Map<String, Object> responses = new LinkedHashMap<>((Map<String, Object>) operation.get("responses"));
                responses.put("default", Map.of("$ref", "#/components/responses/Problem"));
                operation.put("responses", responses);
                return operation;
            });
            return operations;
        });
    }

    private Map<String, Object> buildProblemSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("status", Map.of("type", "integer"));
        props.put("title", Map.of("type", "string"));
        props.put("detail", Map.of("type", "string", "description", "In the language of the request"));
        props.put("instance", Map.of("type", "string"));
        props.put("code", Map.of("type", "string", "enum", Arrays.stream(ErrorCode.values()).map(Enum::name).toList()));
        props.put("correlationId", Map.of("type", "string"));
        props.put("details", Map.of("type", "array", "items", Map.of("type", "object", "properties",
                Map.of("field", Map.of("type", "string"), "message", Map.of("type", "string")))));
        return Map.of("type", "object", "properties", props);
    }

    private void addExtras(Map<String, Object> paths) {
        String basePath = normalizePath(properties.getBasePath());
        for (ExportDataset<?> dataset : extras.exports()) {
            List<Object> parameters = new ArrayList<>();
            parameters.add(formatParam());
            for (String filter : new TreeSet<>(dataset.filters())) {
                parameters.add(Map.of("name", filter, "in", "query", "required", false,
                        "schema", Map.of("type", "string")));
            }
            paths.put(basePath + "/exports/" + dataset.id(), get("Export " + dataset.id(),
                    "exportDataset_" + dataset.id(), "Exports", parameters, "File download"));
        }
        if (extras.exportJobs()) {
            String jobs = basePath + "/exports/jobs";
            var id = Map.of("name", "id", "in", "path", "required", true, "schema", Map.of("type", "string"));
            paths.put(jobs, get("Background exports of the current user", "listExportJobs", "Exports",
                    List.of(), "The exports"));
            paths.put(jobs + "/{id}", get("Progress of a background export", "getExportJob", "Exports",
                    List.of(id), "The export"));
            paths.put(jobs + "/{id}/file", get("File of a finished background export", "downloadExportJob", "Exports",
                    List.of(id), "File download"));
        }
        for (ImportDataset dataset : extras.imports()) {
            String path = basePath + "/imports/" + dataset.id();
            paths.put(path, buildImportOperation(dataset.id(), "importDataset_" + dataset.id(), "Imports"));
            paths.put(path + "/template",
                    buildImportTemplateOperation("importDatasetTemplate_" + dataset.id(), "Imports"));
        }
        if (extras.auditVerification()) {
            paths.put(basePath + "/audit/verify", get("Check that the audit trail was not altered", "verifyAudit",
                    "Audit", List.of(), "Result of the check"));
        }
    }

    private static Map<String, Object> get(String summary, String operationId, String tag, List<?> parameters,
                                           String result) {
        return Map.of("get", Map.of("summary", summary, "operationId", operationId, "tags", List.of(tag),
                "parameters", parameters, "responses", Map.of("200", Map.of("description", result))));
    }

    private static Map<String, Object> queryParam(String name, String description) {
        return Map.of("name", name, "in", "query", "required", false,
                "schema", Map.of("type", "string"), "description", description);
    }

    private static Map<String, Object> formatParam() {
        return Map.of("name", "format", "in", "query", "required", true,
                "schema", Map.of("type", "string", "enum", List.of("csv", "xlsx", "pdf")));
    }

    private Map<String, Object> buildImportOperation(String name, String operationId, String tag) {
        return Map.of("post", Map.of(
                "summary", "Import " + name + " from a CSV or XLSX file",
                "operationId", operationId,
                "tags", List.of(tag),
                "parameters", List.of(
                        choice("dryRun", "false", "true"), choice("mode", "all", "partial"),
                        choice("report", "json", "csv")),
                "requestBody", Map.of("required", true, "content", Map.of("multipart/form-data", Map.of("schema",
                        Map.of("type", "object", "required", List.of("file"), "properties",
                                Map.of("file", Map.of("type", "string", "format", "binary")))))),
                "responses", Map.of(
                        "200", Map.of("description", "Report: rows imported and rows refused"),
                        "422", Map.of("description", "At least one row is refused, nothing was written"))
        ));
    }

    private Map<String, Object> buildImportTemplateOperation(String operationId, String tag) {
        return Map.of("get", Map.of(
                "summary", "Empty file to fill in and import",
                "operationId", operationId,
                "tags", List.of(tag),
                "parameters", List.of(choice("format", "csv", "xlsx")),
                "responses", Map.of("200", Map.of("description", "File download"))
        ));
    }

    /** The first value is the default one. */
    private static Map<String, Object> choice(String name, String... values) {
        return Map.of("name", name, "in", "query", "required", false,
                "schema", Map.of("type", "string", "enum", List.of(values), "default", values[0]));
    }

    private Map<String, Object> buildInfo() {
        var openapi = properties.getOpenapi();
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", openapi.getTitle());
        info.put("version", openapi.getVersion());
        info.put("description", openapi.getDescription());
        return info;
    }

    private Map<String, Object> buildPaths() {
        Map<String, Object> paths = new LinkedHashMap<>();
        String basePath = normalizePath(properties.getBasePath());

        for (EntityMetadata meta : entities) {
            String collectionPath = basePath + "/" + meta.path();
            String paramName = meta.hasCustomLookupField() ? meta.lookupFieldName() : "id";
            String itemPath = collectionPath + "/{" + paramName + "}";

            if (meta.isOperationAllowed(CrudOperation.LIST) || meta.isOperationAllowed(CrudOperation.CREATE)) {
                paths.put(collectionPath, buildCollectionOperations(meta));
            }
            if (meta.isOperationAllowed(CrudOperation.READ) || meta.isOperationAllowed(CrudOperation.UPDATE)
                    || meta.isOperationAllowed(CrudOperation.DELETE)) {
                paths.put(itemPath, buildItemOperations(meta));
            }
            if (meta.exportEnabled() && meta.isOperationAllowed(CrudOperation.LIST)) {
                paths.put(collectionPath + "/export", buildExportOperation(meta));
            }
            if (extras.stats().test(meta)) {
                paths.put(collectionPath + "/stats", buildStatsOperation(meta));
            }
            if (properties.getImport().isEnabled() && meta.importable()
                    && meta.isOperationAllowed(CrudOperation.CREATE)) {
                paths.put(collectionPath + "/import", 
                        buildImportOperation(meta.entityName(), "import" + meta.entityName(), meta.entityName()));
                paths.put(collectionPath + "/import/template", 
                        buildImportTemplateOperation("importTemplate" + meta.entityName(), meta.entityName()));
            }
            if (meta.bulkEnabled() && (meta.isOperationAllowed(CrudOperation.CREATE)
                    || meta.isOperationAllowed(CrudOperation.UPDATE) || meta.isOperationAllowed(CrudOperation.DELETE))) {
                paths.put(collectionPath + "/bulk", buildBulkOperations(meta));
            }
            if (meta.isRestorable()) {
                paths.put(itemPath + "/restore", buildRestoreOperation(meta));
            }
            if (meta.auditEnabled()) {
                paths.put(itemPath + "/history", buildHistoryOperation(meta));
            }
        }
        return paths;
    }

    private Map<String, Object> buildCollectionOperations(EntityMetadata meta) {
        Map<String, Object> ops = new LinkedHashMap<>();
        if (meta.isOperationAllowed(CrudOperation.LIST)) {
            ops.put("get", buildListOperation(meta));
        }
        if (meta.isOperationAllowed(CrudOperation.CREATE)) {
            ops.put("post", buildCreateOperation(meta));
        }
        return ops;
    }

    private Map<String, Object> buildItemOperations(EntityMetadata meta) {
        Map<String, Object> ops = new LinkedHashMap<>();
        if (meta.isOperationAllowed(CrudOperation.READ)) {
            ops.put("get", buildReadOperation(meta));
        }
        if (meta.isOperationAllowed(CrudOperation.UPDATE)) {
            ops.put("put", buildUpdateOperation(meta));
        }
        if (meta.isOperationAllowed(CrudOperation.DELETE)) {
            ops.put("delete", buildDeleteOperation(meta));
        }
        return ops;
    }

    private Map<String, Object> buildListOperation(EntityMetadata meta) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("summary", "List " + meta.entityName());
        op.put("operationId", "list" + meta.entityName());
        op.put("tags", List.of(meta.entityName()));
        op.put("parameters", buildListParameters(meta));
        op.put("responses", Map.of(
                "200", Map.of(
                        "description", "Paginated list of " + meta.entityName(),
                        "content", jsonContent(ref(meta.entityName() + "ListResponse"))
                )
        ));
        return op;
    }

    private Map<String, Object> buildCreateOperation(EntityMetadata meta) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("summary", "Create " + meta.entityName());
        op.put("operationId", "create" + meta.entityName());
        op.put("tags", List.of(meta.entityName()));
        op.put("requestBody", Map.of(
                "required", true,
                "content", jsonContent(ref(meta.entityName() + "CreateInput"))
        ));
        op.put("responses", Map.of(
                "201", Map.of(
                        "description", meta.entityName() + " created",
                        "content", jsonContent(ref(meta.entityName() + "Response"))
                )
        ));
        return op;
    }

    private Map<String, Object> buildReadOperation(EntityMetadata meta) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("summary", "Get " + meta.entityName() + " by ID");
        op.put("operationId", "get" + meta.entityName() + "ById");
        op.put("tags", List.of(meta.entityName()));
        op.put("parameters", List.of(idPathParam(meta), expandParam()));
        op.put("responses", Map.of(
                "200", Map.of(
                        "description", meta.entityName() + " found",
                        "content", jsonContent(ref(meta.entityName() + "Response"))
                ),
                "404", Map.of("description", "Not found")
        ));
        return op;
    }

    private Map<String, Object> buildUpdateOperation(EntityMetadata meta) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("summary", "Update " + meta.entityName());
        op.put("operationId", "update" + meta.entityName());
        op.put("tags", List.of(meta.entityName()));
        op.put("parameters", List.of(idPathParam(meta)));
        op.put("requestBody", Map.of(
                "required", true,
                "content", jsonContent(ref(meta.entityName() + "UpdateInput"))
        ));
        op.put("responses", Map.of(
                "200", Map.of(
                        "description", meta.entityName() + " updated",
                        "content", jsonContent(ref(meta.entityName() + "Response"))
                ),
                "404", Map.of("description", "Not found")
        ));
        return op;
    }

    private Map<String, Object> buildDeleteOperation(EntityMetadata meta) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("summary", "Delete " + meta.entityName());
        op.put("operationId", "delete" + meta.entityName());
        op.put("tags", List.of(meta.entityName()));
        op.put("parameters", List.of(idPathParam(meta)));
        op.put("responses", Map.of(
                "204", Map.of("description", "Deleted"),
                "404", Map.of("description", "Not found")
        ));
        return op;
    }

    private Map<String, Object> buildExportOperation(EntityMetadata meta) {
        Map<String, Object> op = new LinkedHashMap<>();
        op.put("get", Map.of(
                "summary", "Export " + meta.entityName(),
                "operationId", "export" + meta.entityName(),
                "tags", List.of(meta.entityName()),
                "parameters", List.of(formatParam(),
                        queryParam("fields", "Columns to export, comma-separated, in that order"),
                        queryParam("search", "Same as in the list, like the filters and the sort"),
                        queryParam("sort", "field,asc or field,desc")),
                "responses", Map.of(
                        "200", Map.of("description", "File download")
                )
        ));
        return op;
    }

    private Map<String, Object> buildStatsOperation(EntityMetadata meta) {
        Map<String, Object> figures = Map.of("type", "object",
                "additionalProperties", Map.of("type", "number", "nullable", true));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("group", Map.of("nullable", true, "description", "Not there without groupBy"));
        row.put("count", Map.of("type", "integer"));
        for (String function : List.of("sum", "avg", "min", "max")) row.put(function, figures);
        Map<String, Object> answer = Map.of("type", "object", "required", List.of("data", "meta"), "properties", Map.of(
                "data", Map.of("type", "array", "items",
                        Map.of("type", "object", "required", List.of("count"), "properties", row)),
                "meta", Map.of("type", "object", "required", List.of("total", "truncated"), "properties", Map.of(
                        "total", Map.of("type", "integer"), "truncated", Map.of("type", "boolean")))));
        return Map.of("get", Map.of(
                "summary", "Figures about " + meta.entityName() + ": how many, sums, averages, per group",
                "operationId", "stats" + meta.entityName(),
                "tags", List.of(meta.entityName()),
                "parameters", List.of(
                        queryParam("groupBy", "One of " + String.join(", ", StatsPlan.groupable(meta))
                                + ". A date is cut with :day, :month or :year"),
                        queryParam("metrics", "Comma-separated. Available: "
                                + String.join(", ", StatsPlan.metricNames(meta))),
                        queryParam("sort", "count, group or one of the metrics, then ,asc or ,desc"),
                        Map.of("name", "size", "in", "query", "required", false, "description", "The most groups to give",
                                "schema", Map.of("type", "integer", "minimum", 1, "maximum", StatsPlan.MAX_GROUPS,
                                        "default", StatsPlan.DEFAULT_GROUPS)),
                        queryParam("search", "Same as in the list, like the filters")),
                "responses", Map.of("200", Map.of("description", "One row per group", "content", jsonContent(answer)))
        ));
    }

    private Map<String, Object> buildBulkOperations(EntityMetadata meta) {
        Map<String, Object> ops = new LinkedHashMap<>();
        if (meta.isOperationAllowed(CrudOperation.CREATE)) {
            ops.put("post", Map.of(
                    "summary", "Bulk create " + meta.entityName(),
                    "operationId", "bulkCreate" + meta.entityName(),
                    "tags", List.of(meta.entityName()),
                    "requestBody", Map.of("required", true,
                            "content", jsonContent(Map.of("type", "array", "items", ref(meta.entityName() + "CreateInput")))),
                    "responses", Map.of("201", Map.of("description", "Bulk result"))
            ));
        }
        if (meta.isOperationAllowed(CrudOperation.UPDATE)) {
            ops.put("put", Map.of(
                    "summary", "Bulk update " + meta.entityName(),
                    "operationId", "bulkUpdate" + meta.entityName(),
                    "tags", List.of(meta.entityName()),
                    "requestBody", Map.of("required", true,
                            "content", jsonContent(Map.of("type", "array", "items", ref(meta.entityName() + "UpdateInput")))),
                    "responses", Map.of("200", Map.of("description", "Bulk result"))
            ));
        }
        if (meta.isOperationAllowed(CrudOperation.DELETE)) {
            ops.put("delete", Map.of(
                    "summary", "Bulk delete " + meta.entityName(),
                    "operationId", "bulkDelete" + meta.entityName(),
                    "tags", List.of(meta.entityName()),
                    "requestBody", Map.of("required", true,
                            "content", jsonContent(Map.of("type", "array", "items", Map.of("type", mapIdType(meta.idType()))))),
                    "responses", Map.of("200", Map.of("description", "Bulk result"))
            ));
        }
        return ops;
    }

    private Map<String, Object> buildRestoreOperation(EntityMetadata meta) {
        return Map.of("post", Map.of(
                "summary", "Restore " + meta.entityName(),
                "operationId", "restore" + meta.entityName(),
                "tags", List.of(meta.entityName()),
                "parameters", List.of(idPathParam(meta)),
                "responses", Map.of(
                        "204", Map.of("description", "Restored"),
                        "404", Map.of("description", "Not found")
                )
        ));
    }

    private Map<String, Object> buildHistoryOperation(EntityMetadata meta) {
        return Map.of("get", Map.of(
                "summary", "Audit history for " + meta.entityName(),
                "operationId", "history" + meta.entityName(),
                "tags", List.of(meta.entityName()),
                "parameters", List.of(idPathParam(meta)),
                "responses", Map.of("200", Map.of("description", "Audit entries"))
        ));
    }

    private List<Map<String, Object>> buildListParameters(EntityMetadata meta) {
        List<Map<String, Object>> params = new ArrayList<>();
        params.add(Map.of("name", "page", "in", "query", "required", false,
                "schema", Map.of("type", "integer", "default", 0)));
        params.add(Map.of("name", "size", "in", "query", "required", false,
                "schema", Map.of("type", "integer", "default", properties.getDefaultPageSize())));
        params.add(Map.of("name", "sort", "in", "query", "required", false,
                "schema", Map.of("type", "string"), "example", "name,asc"));
        params.add(Map.of("name", "search", "in", "query", "required", false,
                "schema", Map.of("type", "string"), "description", "Full-text search across String fields"));
        params.add(expandParam());
        return params;
    }

    /** What a generator of typed clients needs and OpenAPI has no word for. */
    private Map<String, Object> describeEntities() {
        Map<String, Object> described = new LinkedHashMap<>();
        for (EntityMetadata meta : entities) {
            Map<String, Object> entity = new LinkedHashMap<>();
            entity.put("schema", meta.entityName());
            entity.put("create", meta.entityName() + "CreateInput");
            entity.put("update", meta.entityName() + "UpdateInput");
            entity.put("key", meta.hasCustomLookupField() ? meta.lookupFieldName() : meta.idFieldName());
            entity.put("operations", java.util.stream.Stream.of(CrudOperation.LIST, CrudOperation.READ,
                            CrudOperation.CREATE, CrudOperation.UPDATE, CrudOperation.DELETE)
                    .filter(meta::isOperationAllowed).map(op -> op.name().toLowerCase(Locale.ROOT)).toList());
            entity.put("filters", GenericCrudService.filterNames(meta));
            described.put(meta.path(), entity);
        }
        return described;
    }

    private Map<String, Object> buildSchemas() {
        Map<String, Object> schemas = new LinkedHashMap<>();
        for (EntityMetadata meta : entities) {
            schemas.put(meta.entityName(), buildEntitySchema(meta));
            schemas.put(meta.entityName() + "Response", buildResponseSchema(meta));
            schemas.put(meta.entityName() + "ListResponse", buildListResponseSchema(meta));
            schemas.put(meta.entityName() + "CreateInput", buildInputSchema(meta, true));
            schemas.put(meta.entityName() + "UpdateInput", buildInputSchema(meta, false));
        }
        return schemas;
    }

    private Map<String, Object> buildResponseSchema(EntityMetadata meta) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of(
                "data", ref(meta.entityName())
        ));
        return schema;
    }

    private Map<String, Object> buildListResponseSchema(EntityMetadata meta) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of(
                "data", Map.of("type", "array", "items", ref(meta.entityName())),
                "meta", Map.of("type", "object", "properties", Map.of(
                        "page", Map.of("type", "integer"),
                        "size", Map.of("type", "integer"),
                        "totalElements", Map.of("type", "integer"),
                        "totalPages", Map.of("type", "integer")
                ))
        ));
        return schema;
    }

    private Map<String, Object> buildEntitySchema(EntityMetadata meta) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> props = new LinkedHashMap<>();
        for (FieldMetadata field : meta.visibleFields()) {
            props.put(field.name(), fieldSchema(field));
        }
        schema.put("properties", props);
        schema.put("required", List.copyOf(props.keySet())); // always there, sometimes null
        return schema;
    }

    private Map<String, Object> buildInputSchema(EntityMetadata meta, boolean forCreate) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> props = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();

        List<FieldMetadata> fields = forCreate ? meta.creatableFields() : meta.updatableFields();
        for (FieldMetadata field : fields) {
            props.put(field.name(), fieldSchema(field));
            if (!field.nullable() && forCreate) {
                required.add(field.name());
            }
        }
        for (ManyToOneDescriptor relation : meta.manyToOneDescriptors()) {
            if (relation.relationField().getName().equals(meta.currentUserFieldName())) continue;
            Map<String, Object> reference = typeSchema(relation.targetIdType());
            if (!relation.required()) reference.put("nullable", true);
            if (props.putIfAbsent(relation.fkFieldName(), reference) == null && relation.required() && forCreate) {
                required.add(relation.fkFieldName());
            }
        }
        schema.put("properties", props);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }

    public static Map<String, Object> fieldSchema(FieldMetadata field) {
        Map<String, Object> schema = typeSchema(field.type());
        if (field.maxLength() != null) {
            schema.put("maxLength", field.maxLength());
        }
        if (field.nullable() && !field.primaryKey()) {
            schema.put("nullable", true);
        }
        return schema;
    }

    public static Map<String, Object> typeSchema(Class<?> type) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", mapJavaType(type));
        String format = mapJavaFormat(type);
        if (format != null) schema.put("format", format);
        if (type.isEnum()) {
            schema.put("enum", Arrays.stream(type.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList());
        }
        if ("array".equals(schema.get("type"))) schema.put("items", Map.of());
        return schema;
    }

    private static String mapJavaType(Class<?> type) {
        if (type == String.class) return "string";
        if (type == Integer.class || type == int.class) return "integer";
        if (type == Long.class || type == long.class) return "integer";
        if (type == Short.class || type == short.class || type == java.math.BigInteger.class) return "integer";
        if (type == Double.class || type == double.class) return "number";
        if (type == Float.class || type == float.class) return "number";
        if (type == BigDecimal.class) return "number";
        if (type == Boolean.class || type == boolean.class) return "boolean";
        if (type == UUID.class) return "string";
        if (java.time.temporal.Temporal.class.isAssignableFrom(type)) return "string";
        if (type.isEnum() || type == byte[].class) return "string";
        if (type.isArray() || Collection.class.isAssignableFrom(type)) return "array";
        return "object";
    }

    private static String mapJavaFormat(Class<?> type) {
        if (type == Long.class || type == long.class) return "int64";
        if (type == Integer.class || type == int.class) return "int32";
        if (type == Float.class || type == float.class) return "float";
        if (type == Double.class || type == double.class) return "double";
        if (type == UUID.class) return "uuid";
        if (type == LocalDate.class) return "date";
        if (type == LocalDateTime.class || type == OffsetDateTime.class || type == java.time.ZonedDateTime.class
                || type == java.time.Instant.class) return "date-time";
        if (type == java.time.LocalTime.class) return "time";
        return null;
    }

    private String mapIdType(Class<?> idType) {
        if (idType == Long.class || idType == long.class) return "integer";
        if (idType == Integer.class || idType == int.class) return "integer";
        return "string";
    }

    private Map<String, Object> idPathParam(EntityMetadata meta) {
        String paramName = meta.hasCustomLookupField() ? meta.lookupFieldName() : "id";
        Class<?> type = meta.hasCustomLookupField() ? meta.lookupFieldType() : meta.idType();
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", mapIdType(type));
        String format = mapJavaFormat(type);
        if (format != null) schema.put("format", format);
        return Map.of(
                "name", paramName,
                "in", "path",
                "required", true,
                "schema", schema
        );
    }

    private Map<String, Object> expandParam() {
        return Map.of(
                "name", "expand",
                "in", "query",
                "required", false,
                "schema", Map.of("type", "string"),
                "description", "Comma-separated relations to expand"
        );
    }

    private Map<String, Object> ref(String schemaName) {
        return Map.of("$ref", "#/components/schemas/" + schemaName);
    }

    private Map<String, Object> jsonContent(Map<String, Object> schema) {
        return Map.of("application/json", Map.of("schema", schema));
    }

    private String normalizePath(String path) {
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (!path.startsWith("/")) path = "/" + path;
        return path;
    }
}
