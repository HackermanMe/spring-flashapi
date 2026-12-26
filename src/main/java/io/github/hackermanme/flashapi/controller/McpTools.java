package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.exception.ErrorMessages.FieldError;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.guard.FeatureGuardHandler;
import io.github.hackermanme.flashapi.openapi.OpenApiGenerator;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.ManyToOneDescriptor;
import io.github.hackermanme.flashapi.service.GenericCrudService;
import io.github.hackermanme.flashapi.service.StatsPlan;
import io.github.hackermanme.flashapi.service.ValueConverter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.ClassUtils;

import java.math.BigInteger;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** What an AI agent can do with one entity: the generated operations, described as tools. */
final class McpTools {

    private static final Set<String> LIST_PARAMETERS = Set.of(
            "page", "size", "sort", "expand", "fields", "format", "reimportable", "search", "deleted",
            "groupBy", "metrics");
    private static final String WAITS = " A person has to approve it: the answer gives the address to send them to.";

    @FunctionalInterface
    interface Run {
        Map<String, Object> with(Map<String, Object> arguments, HttpServletRequest request);
    }

    /**
     * @param operation what the caller must be allowed to do
     * @param approval  a person must confirm it
     */
    record Tool(String name, FlashController controller, CrudOperation operation, Run run, Map<String, Object> spec,
                boolean approval) {}

    private final FlashController controller;
    private final EntityMetadata meta;
    private final FeatureGuardHandler featureGuard;
    private final ErrorMessages errors;
    private final Set<CrudOperation> approve;
    private final int defaultPageSize;
    private final int maxPageSize;
    private final Map<String, Class<?>> creatable;
    private final Map<String, Class<?>> updatable;
    private final List<Tool> tools = new ArrayList<>();

    McpTools(FlashController controller, FeatureGuardHandler featureGuard, ErrorMessages errors,
             Set<CrudOperation> approve, int defaultPageSize, int maxPageSize) {
        this.controller = controller;
        this.meta = controller.getMetadata();
        this.featureGuard = featureGuard;
        this.errors = errors;
        this.approve = approve;
        this.defaultPageSize = defaultPageSize;
        this.maxPageSize = maxPageSize;
        this.creatable = writable(meta, meta.creatableFields());
        this.updatable = writable(meta, meta.updatableFields());
    }

    /** The tenant and the current user are filled in for the caller. */
    static Map<String, Class<?>> writable(EntityMetadata meta, List<FieldMetadata> fields) {
        Map<String, Class<?>> types = new LinkedHashMap<>();
        for (FieldMetadata field : fields) {
            if (!field.name().equals(meta.tenantField()) && !field.name().equals(meta.currentUserFieldName())) {
                types.put(field.name(), field.type());
            }
        }
        for (ManyToOneDescriptor relation : meta.manyToOneDescriptors()) {
            if (!relation.relationField().getName().equals(meta.currentUserFieldName())
                    && !relation.relationField().isAnnotationPresent(FlashHidden.class)) {
                types.put(relation.fkFieldName(), relation.targetIdType());
            }
        }
        return types;
    }

    /** The scope is checked, not asked for: its refusal says what is missing. */
    static boolean isRequired(EntityMetadata meta, FieldMetadata field) {
        return !field.nullable() && !field.name().equals(meta.scopeField());
    }

    /** @param generated whether FlashAPI still answers this route: the application may have replaced it by its own */
    List<Tool> build(Set<CrudOperation> offered, Predicate<String> generated) {
        String one = snake(meta.entityName());
        String many = snake(meta.path());
        String label = one.replace('_', ' ');
        String key = meta.hasCustomLookupField() ? meta.lookupFieldName() : meta.idFieldName();
        Map<String, Object> id = Map.of("id",
                Map.of("type", List.of("integer", "string"), "description", "The " + key + " of the " + label));
        Map<String, Object> dryRun = Map.of("dry_run", Map.of("type", "boolean", "default", false,
                "description", "Check and preview, change nothing"));

        if (offered.contains(CrudOperation.LIST) && generated.test("list")) {
            add("list_" + many, CrudOperation.LIST, this::list,
                    "Find " + many.replace('_', ' ') + ": filter, search, sort, page.",
                    listProperties(), List.of(), Map.of("readOnlyHint", true));
        }
        if (offered.contains(CrudOperation.LIST) && controller.hasStats() && generated.test("stats")) {
            add("stats_" + many, CrudOperation.LIST, this::stats, "Count " + many.replace('_', ' ')
                            + ", add up or average their numbers, per group. Use it instead of reading every page.",
                    statsProperties(), List.of(), Map.of("readOnlyHint", true));
        }
        if (offered.contains(CrudOperation.READ) && generated.test("getById")) {
            add("get_" + one, CrudOperation.READ, (args, request) -> Map.of("data", controller.show(identifier(args))),
                    "Read one " + label + " by its " + key + ".", id, List.of("id"), Map.of("readOnlyHint", true));
            if (meta.auditEnabled() && generated.test("history")) {
                add(one + "_history", CrudOperation.READ, (args, request) -> controller.history(identifier(args)).getBody(),
                        "Who created, changed or deleted one " + label + ", and when.",
                        id, List.of("id"), Map.of("readOnlyHint", true));
            }
        }
        if (offered.contains(CrudOperation.CREATE) && generated.test("create")) {
            Map<String, Object> data = data(creatable);
            List<String> required = meta.creatableFields().stream()
                    .filter(field -> creatable.containsKey(field.name()) && isRequired(meta, field))
                    .map(FieldMetadata::name).toList();
            if (!required.isEmpty()) data.put("required", required);
            add("create_" + one, CrudOperation.CREATE, this::create, "Create one " + label + ".",
                    merge(Map.of("data", data), dryRun), List.of("data"), Map.of("destructiveHint", false));
        }
        if (offered.contains(CrudOperation.UPDATE) && generated.test("update")) {
            add("update_" + one, CrudOperation.UPDATE, this::update,
                    "Change some fields of one " + label + ", the others stay."
                            + (approve.contains(CrudOperation.UPDATE) ? WAITS : ""),
                    merge(id, Map.of("data", data(updatable)), dryRun), List.of("id", "data"),
                    Map.of("destructiveHint", true, "idempotentHint", true));
        }
        if (offered.contains(CrudOperation.DELETE) && generated.test("delete")) {
            add("delete_" + one, CrudOperation.DELETE, this::delete,
                    "Delete one " + label + "."
                            + (meta.softDelete() ? " It can be restored." : " This cannot be undone.")
                            + (approve.contains(CrudOperation.DELETE) ? WAITS : ""),
                    merge(id, dryRun), List.of("id"), Map.of("destructiveHint", true, "idempotentHint", true));
            if (meta.isRestorable() && generated.test("restore")) {
                // the right the restore route asks for
                add("restore_" + one, CrudOperation.UPDATE, this::restore, "Bring back one deleted " + label + ".",
                        id, List.of("id"), Map.of("destructiveHint", false, "idempotentHint", true));
            }
        }
        return tools;
    }

    private void add(String name, CrudOperation operation, Run run, String description, Map<String, Object> properties,
                     List<String> required, Map<String, Object> hints) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("name", name);
        spec.put("description", description);
        spec.put("inputSchema", Map.of("type", "object", "properties", properties, "required", required,
                "additionalProperties", false));
        Map<String, Object> annotations = new LinkedHashMap<>(Map.of("readOnlyHint", false, "openWorldHint", false));
        annotations.putAll(hints);
        spec.put("annotations", annotations);
        boolean approval = approve.contains(operation) && (name.startsWith("update_") || name.startsWith("delete_"));
        tools.add(new Tool(name, controller, operation, run, spec, approval));
    }

    private Map<String, Object> listProperties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        Map<String, Object> filters = new LinkedHashMap<>();
        GenericCrudService.filterNames(meta).forEach(name -> filters.put(name, Map.of()));
        properties.put("filters", Map.of("type", "object", "properties", filters, "description",
                "Field to value, all must match. Other comparisons: field.operator with one of "
                        + String.join(", ", GenericCrudService.filterOperators()) + ". Example: {\"id.gt\": 10}"));
        properties.put("search", Map.of("type", "string", "description", "Text to find in the text fields"));
        properties.put("sort", Map.of("type", "string", "description", "field,asc or field,desc"));
        properties.put("page", Map.of("type", "integer", "minimum", 0, "default", 0));
        properties.put("size", Map.of("type", "integer", "minimum", 1, "maximum", maxPageSize, "default", defaultPageSize));
        properties.put("fields", Map.of("type", "array", "description", "Only these fields, to read less",
                "items", Map.of("type", "string",
                        "enum", meta.visibleFields().stream().map(FieldMetadata::name).sorted().toList())));
        if (meta.softDelete()) {
            properties.put("deleted", Map.of("type", "boolean", "default", false,
                    "description", "The deleted records instead"));
        }
        return properties;
    }

    private Map<String, Object> statsProperties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("group_by", Map.of("type", "string", "description", "One of "
                + String.join(", ", StatsPlan.groupable(meta)) + ". A date can be cut: date:day, date:month or date:year"));
        List<String> metrics = StatsPlan.metricNames(meta);
        if (!metrics.isEmpty()) {
            properties.put("metrics", Map.of("type", "array", "items", Map.of("type", "string", "enum", metrics),
                    "description", "Besides the count, which is always given"));
        }
        properties.putAll(listProperties());
        List.of("page", "fields").forEach(properties::remove);
        properties.put("sort", Map.of("type", "string", "description", "count, group or a metric, then ,asc or ,desc"));
        properties.put("size", Map.of("type", "integer", "minimum", 1, "maximum", StatsPlan.MAX_GROUPS,
                "default", StatsPlan.DEFAULT_GROUPS));
        return properties;
    }

    private Map<String, Object> data(Map<String, Class<?>> writable) {
        Map<String, Object> properties = new LinkedHashMap<>();
        writable.forEach((name, type) -> {
            FieldMetadata field = meta.fieldsByName().get(name);
            properties.put(name, field != null ? nullableAsType(OpenApiGenerator.fieldSchema(field))
                    : nullableAsType(OpenApiGenerator.typeSchema(type)));
        });
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("additionalProperties", false);
        return schema;
    }

    /** JSON Schema has no "nullable", which belongs to OpenAPI 3.0. */
    private static Map<String, Object> nullableAsType(Map<String, Object> schema) {
        Map<String, Object> standard = new LinkedHashMap<>(schema);
        if (Boolean.TRUE.equals(standard.remove("nullable"))) {
            standard.put("type", List.of(standard.get("type"), "null"));
            if (standard.get("enum") instanceof List<?> values) {
                List<Object> all = new ArrayList<>(values);
                all.add(null);
                standard.put("enum", all);
            }
        }
        return standard;
    }

    @SafeVarargs
    private static Map<String, Object> merge(Map<String, Object>... parts) {
        Map<String, Object> all = new LinkedHashMap<>();
        for (Map<String, Object> part : parts) all.putAll(part);
        return all;
    }

    static String snake(String name) {
        return name.replaceAll("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])", "_")
                .replaceAll("[^A-Za-z0-9]+", "_").toLowerCase(Locale.ROOT);
    }

    // --- what they do ---

    private Map<String, Object> stats(Map<String, Object> args, HttpServletRequest request) {
        Map<String, String> params = selection(args, "search", "sort", "size", "deleted");
        if (args.get("group_by") != null) params.put("groupBy", args.get("group_by").toString());
        if (args.get("metrics") instanceof Collection<?> metrics) params.put("metrics", joined(metrics));
        return controller.stats(params).getBody();
    }

    private Map<String, Object> list(Map<String, Object> args, HttpServletRequest request) {
        Map<String, String> params = selection(args, "search", "sort", "page", "size", "deleted");
        if (args.get("fields") instanceof Collection<?> fields) params.put("fields", joined(fields));
        return controller.list(params).getBody();
    }

    private static String joined(Collection<?> values) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** The filters, checked, and these parameters. */
    private Map<String, String> selection(Map<String, Object> args, String... names) {
        Map<String, String> params = new HashMap<>();
        if (args.get("filters") instanceof Map<?, ?> filters) {
            filters.forEach((name, value) -> {
                // an attribute can have the name of a parameter of the route
                String key = LIST_PARAMETERS.contains(name.toString()) ? name + ".eq" : name.toString();
                params.put(key, value instanceof Collection<?> values ? joined(values) : String.valueOf(value));
            });
        }
        controller.requireKnownFilters(params.keySet());
        for (String name : names) {
            if (args.get(name) != null) params.put(name, args.get(name).toString());
        }
        return params;
    }

    private Map<String, Object> create(Map<String, Object> args, HttpServletRequest request) {
        Map<String, Object> data = checked(args.get("data"), creatable);
        featureGuard.checkLimit(meta, request);
        if (isDryRun(args)) return Map.of("dry_run", true, "data", controller.rehearseCreate(data));
        return controller.create(data).getBody();
    }

    private Map<String, Object> update(Map<String, Object> args, HttpServletRequest request) {
        Map<String, Object> data = checked(args.get("data"), updatable);
        Object id = identifier(args);
        controller.requireOwner(id);
        if (isDryRun(args)) return Map.of("dry_run", true, "changes", controller.rehearseUpdate(id, data));
        return controller.update(id, data).getBody();
    }

    private Map<String, Object> delete(Map<String, Object> args, HttpServletRequest request) {
        Object id = identifier(args);
        controller.requireOwner(id);
        if (isDryRun(args)) return Map.of("dry_run", true, "would_delete", controller.showIfReadable(id));
        controller.delete(id);
        return Map.of("deleted", true, "id", args.get("id"));
    }

    private Map<String, Object> restore(Map<String, Object> args, HttpServletRequest request) {
        featureGuard.checkLimit(meta, request);
        Object id = identifier(args);
        controller.restore(id);
        return Map.of("data", controller.show(id));
    }

    static boolean isDryRun(Map<String, Object> args) {
        return Boolean.TRUE.equals(args.get("dry_run"));
    }

    private Object identifier(Map<String, Object> args) {
        return controller.identifier(args.get("id"));
    }

    // --- what they accept: a guess is refused with the reason, where a route would ignore the field ---

    @SuppressWarnings("unchecked")
    static void checkArguments(Map<String, Object> inputSchema, Map<String, Object> arguments) {
        var properties = (Map<String, Map<String, Object>>) inputSchema.get("properties");
        List<FieldError> refused = new ArrayList<>();
        for (String name : (List<String>) inputSchema.get("required")) {
            if (arguments.get(name) == null) refused.add(new FieldError(name, "Field required"));
        }
        arguments.forEach((name, value) -> {
            if (!properties.containsKey(name)) {
                refused.add(new FieldError(name, "Unknown argument. Available: " + String.join(", ", properties.keySet())));
                return;
            }
            Object type = properties.get(name).get("type");
            List<Object> types = type instanceof List<?> several ? (List<Object>) several : List.of(type);
            if (value != null && types.stream().noneMatch(accepted -> isOfType(value, accepted))) {
                refused.add(new FieldError(name, "Must be of type "
                        + types.stream().map(Object::toString).collect(Collectors.joining(" or "))));
            }
        });
        if (!refused.isEmpty()) throw refuse(refused);
    }

    private static boolean isOfType(Object value, Object type) {
        return switch (type.toString()) {
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof Collection<?>;
            case "integer" -> isWhole(value);
            case "number" -> value instanceof Number;
            case "boolean" -> value instanceof Boolean;
            default -> value instanceof String;
        };
    }

    private static boolean isWhole(Object value) {
        return value instanceof Integer || value instanceof Long || value instanceof BigInteger;
    }

    private Map<String, Object> checked(Object sent, Map<String, Class<?>> writable) {
        if (!(sent instanceof Map<?, ?> data) || data.isEmpty()) {
            throw refuse(List.of(new FieldError("data", "Must be an object with at least one field")));
        }
        Map<String, Object> accepted = new LinkedHashMap<>();
        List<FieldError> refused = new ArrayList<>();
        data.forEach((key, value) -> {
            String name = key.toString();
            String problem = !writable.containsKey(name)
                    ? "Unknown or read-only field. Available: " + String.join(", ", writable.keySet())
                    : problem(name, writable.get(name), value);
            if (problem != null) refused.add(new FieldError(name, problem));
            accepted.put(name, value);
        });
        if (!refused.isEmpty()) throw refuse(refused);
        return accepted;
    }

    private String problem(String name, Class<?> type, Object value) {
        FieldMetadata field = meta.fieldsByName().get(name);
        if (value == null) {
            return type.isPrimitive() || field != null && !field.nullable() ? "Cannot be empty" : null;
        }
        Class<?> boxed = ClassUtils.resolvePrimitiveIfNecessary(type);
        if (!ValueConverter.supports(boxed)) return null; // the persistence layer knows this type, not us
        Object expected = OpenApiGenerator.typeSchema(boxed).get("type");
        if (!isOfType(value, expected)) return "Must be of type " + expected;
        try {
            ValueConverter.convert(value.toString(), boxed);
        } catch (FlashApiException e) {
            return errors.explain(e).message();
        }
        if (value instanceof String text && field != null && field.maxLength() != null
                && text.length() > field.maxLength()) {
            return "At most " + field.maxLength() + " characters";
        }
        return null;
    }

    private static FlashApiException refuse(List<FieldError> details) {
        return new FlashApiException(ErrorCode.VALIDATION_FAILED).with("details", details);
    }
}
