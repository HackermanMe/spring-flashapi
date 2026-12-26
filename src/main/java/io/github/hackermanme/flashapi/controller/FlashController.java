package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.annotation.FlashExportExclude;
import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashWriteOnly;
import io.github.hackermanme.flashapi.audit.AuditOrigin;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import io.github.hackermanme.flashapi.registry.EntityFields;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import io.github.hackermanme.flashapi.bulk.BulkResult;
import io.github.hackermanme.flashapi.bulk.BulkHandler;
import io.github.hackermanme.flashapi.bulk.BulkResponse;
import io.github.hackermanme.flashapi.cache.FlashCacheManager;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.dataimport.ImportColumn;
import io.github.hackermanme.flashapi.dataimport.ImportDataset;
import io.github.hackermanme.flashapi.export.ExportColumn;
import io.github.hackermanme.flashapi.export.ExportFormat;
import io.github.hackermanme.flashapi.export.ExportHandler;
import io.github.hackermanme.flashapi.export.RowSource;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.ManyToOneDescriptor;
import io.github.hackermanme.flashapi.relation.RelationExpander;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.security.SecurityResult;
import io.github.hackermanme.flashapi.tenant.OwnerContext;
import io.github.hackermanme.flashapi.tenant.ScopeContext;
import io.github.hackermanme.flashapi.tenant.Scopes;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.service.FlashCrudOperations;
import io.github.hackermanme.flashapi.service.FlashWriteOperations;
import io.github.hackermanme.flashapi.service.GenericCrudService;
import io.github.hackermanme.flashapi.service.StatsPlan;
import io.github.hackermanme.flashapi.service.ValueConverter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.util.*;
import java.util.function.Supplier;

/**
 * Handles HTTP requests for a single @FlashEntity.
 * One instance per entity, created at startup. Stateless and thread-safe.
 * Delegates to a custom FlashCrudOperations if available, otherwise uses GenericCrudService.
 */
public final class FlashController {

    private static final Set<String> RESERVED_PARAMS = Set.of(
            "page", "size", "sort", "expand", "fields", "format", "reimportable");

    private final EntityMetadata metadata;
    private final GenericCrudService crudService;
    /** The application's service when it handles the writes, else null. */
    private final FlashWriteOperations<Object, Object> writeService;
    /** The same service when it handles the reads as well, else null. */
    private final FlashCrudOperations<Object, Object> customService;
    private final ExportHandler exportHandler;
    private final BulkHandler bulkHandler;
    private final RelationExpander relationExpander;
    private final FlashCacheManager cacheManager;
    private final SecurityEvaluator securityEvaluator;
    private final int defaultPageSize;
    private final int maxPageSize;
    private final boolean strictFilters;
    /** Some attributes are only read when they are asked for, which needs an open session. */
    private final boolean readsLater;

    public FlashController(EntityMetadata metadata, GenericCrudService crudService,
                           FlashWriteOperations<Object, Object> writeService,
                           ExportHandler exportHandler, BulkHandler bulkHandler,
                           RelationExpander relationExpander, FlashCacheManager cacheManager,
                           SecurityEvaluator securityEvaluator, int defaultPageSize, int maxPageSize,
                           boolean strictFilters) {
        this.metadata = metadata;
        this.crudService = crudService;
        this.writeService = writeService;
        this.customService = writeService instanceof FlashCrudOperations<Object, Object> full ? full : null;
        this.exportHandler = exportHandler;
        this.bulkHandler = bulkHandler;
        this.relationExpander = relationExpander;
        this.cacheManager = cacheManager;
        this.securityEvaluator = securityEvaluator;
        this.defaultPageSize = defaultPageSize;
        this.strictFilters = strictFilters;
        this.readsLater = metadata.fields().stream().anyMatch(EntityFields::isReadLater);
        this.maxPageSize = Math.max(1, maxPageSize);
    }

    /** Refuses the request unless the current user may modify this record. */
    void requireOwner(Object id) {
        requireOwner(() -> find(id));
    }

    private Optional<Object> find(Object id) {
        return customService != null
                ? customService.findById(id).map(e -> (Object) e)
                : crudService.findById(metadata, id);
    }

    // --- for the AI agents ---

    Object identifier(Object raw) {
        return ValueConverter.identifier(metadata, raw);
    }

    Map<String, Object> show(Object id) {
        return reading(Set.of(), () -> serialize(find(id).orElseThrow(this::notFound), Set.of(), Set.of()));
    }

    /** Whoever may delete a record is not always allowed to read it. */
    Map<String, Object> showIfReadable(Object id) {
        Map<String, Object> shown = show(id);
        return securityEvaluator.evaluate(metadata, CrudOperation.READ) == SecurityResult.ALLOWED
                ? shown : Map.of("id", id);
    }

    /** The record a create would give. Leaves nothing behind. */
    Map<String, Object> rehearseCreate(Map<String, Object> body) {
        requireOwnAssignment(body);
        return crudService.rehearse(() -> {
            Map<String, Object> created = serialize(crudService.create(metadata, body), Set.of(), Set.of());
            if (metadata.primaryKeyField().autoGenerated()) created.remove(metadata.idFieldName());
            return created;
        });
    }

    /** What an update would change among the attributes that are sent. Leaves nothing behind. */
    Map<String, Object> rehearseUpdate(Object id, Map<String, Object> body) {
        requireOwnAssignment(body);
        return crudService.rehearse(() -> {
            Map<String, Object> before = attributes(find(id).orElseThrow(this::notFound), body.keySet());
            Map<String, Object> after = attributes(
                    crudService.update(metadata, id, body).orElseThrow(this::notFound), body.keySet());
            Map<String, Object> changes = new LinkedHashMap<>();
            after.forEach((name, value) -> {
                if (Objects.equals(before.get(name), value)) return;
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("from", before.get(name));
                change.put("to", value);
                changes.put(name, change);
            });
            return changes;
        });
    }

    private Map<String, Object> attributes(Object entity, Set<String> names) {
        Map<String, Object> shown = serialize(entity, Set.of(), Set.of());
        metadata.manyToOneByFkName().forEach((name, relation) -> shown.put(name, crudService.relatedId(relation, entity)));
        shown.keySet().retainAll(names);
        return shown;
    }

    /** Changes with any attribute of the record, shown or not. */
    String fingerprint(Object id) {
        return reading(Set.of(), () -> fingerprintOf(find(id).orElseThrow(this::notFound)));
    }

    private String fingerprintOf(Object entity) {
        TreeMap<String, String> state = new TreeMap<>();
        try {
            EntityFields.values(metadata.fields(), entity).forEach((name, value) -> state.put(name, String.valueOf(value)));
            for (ManyToOneDescriptor relation : metadata.manyToOneDescriptors()) {
                state.put(relation.fkFieldName(), String.valueOf(crudService.relatedId(relation, entity)));
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(filterKey(state).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot read " + metadata.entityName(), e);
        }
    }

    private void requireOwner(Supplier<Optional<Object>> lookup) {
        if (!metadata.hasOwnerField() || securityEvaluator == null) return;
        Object entity = lookup.get().orElseThrow(this::notFound);
        switch (securityEvaluator.evaluateOwnership(metadata, entity)) {
            case FORBIDDEN -> throw new FlashApiException(ErrorCode.NOT_OWNER);
            case UNAUTHENTICATED -> throw new FlashApiException(ErrorCode.AUTHENTICATION_REQUIRED);
            case ALLOWED -> { }
        }
    }

    private FlashApiException notFound() {
        return new FlashApiException(ErrorCode.NOT_FOUND, metadata.entityName());
    }

    /** Without this, anyone could create records in another user's name or give theirs away. */
    private void requireOwnAssignment(Map<String, Object> body) {
        if (!metadata.hasOwnerField() || securityEvaluator == null) return;
        String owner = metadata.ownerFieldName();
        // the built-in service overwrites the current-user field itself
        if (writeService == null && owner.equals(metadata.currentUserFieldName())) return;
        for (String key : List.of(owner, owner + "Id")) {
            if (body.containsKey(key) && !securityEvaluator.mayAssignOwner(metadata, body.get(key))) {
                throw new FlashApiException(ErrorCode.OWNER_NOT_ASSIGNABLE);
            }
        }
    }

    private Object createOne(Map<String, Object> body) {
        requireOwnAssignment(body);
        if (writeService == null) return crudService.create(metadata, body);
        return crudService.create(metadata, writeService,
                writesOnly() ? crudService.confineCreate(metadata, body) : body);
    }

    private Optional<Object> updateOne(Object id, Map<String, Object> body) {
        requireOwnAssignment(body);
        if (writeService == null) return crudService.update(metadata, id, body);
        if (!writesOnly()) return crudService.update(metadata, writeService, id, body);
        return isVisible(id)
                ? crudService.update(metadata, writeService, id, crudService.confineUpdate(metadata, body))
                : Optional.empty();
    }

    private boolean deleteOne(Object id) {
        if (writeService == null) return crudService.delete(metadata, id);
        return (!writesOnly() || isVisible(id)) && crudService.delete(metadata, writeService, id);
    }

    /** Reads are generated: the generated query knows which records the caller may touch. */
    private boolean writesOnly() {
        return writeService != null && customService == null;
    }

    private boolean isVisible(Object id) {
        return crudService.findById(metadata, id).isPresent();
    }

    private String cacheKey(String suffix) {
        // relation filters can reach tenant data even from an entity that has no tenant itself
        String tenant = TenantContext.get();
        String key = tenant != null ? tenant + "|" + suffix : suffix;
        Scopes scopes = ScopeContext.get();
        if (scopes != null) {
            key = (scopes.unrestricted() ? "*" : new TreeSet<>(scopes.values()).toString()) + "|" + key;
        }
        OwnerContext.Reader reader = OwnerContext.get();
        return reader == null ? key
                : new TreeSet<>(reader.authorities()) + reader.identifier() + "|" + key;
    }

    /** Encoded, so that a value containing "=" and "," cannot pass for another set of filters. */
    private static String filterKey(Map<String, String> filters) {
        return new TreeMap<>(filters).entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&", "{", "}"));
    }

    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> list(Map<String, String> params) {
        if (!metadata.isOperationAllowed(CrudOperation.LIST)) {
            throw methodNotAllowed();
        }

        Map<String, String> mutable = new HashMap<>(params);
        int page = extractInt(mutable.remove("page"), 0);
        int size = Math.clamp(extractInt(mutable.remove("size"), defaultPageSize), 1, maxPageSize);
        String sortParam = mutable.remove("sort");
        Set<String> expandFields = parseExpand(mutable.remove("expand"));
        Set<String> selectedFields = parseFields(mutable.remove("fields"));
        RESERVED_PARAMS.forEach(mutable::remove);

        checkFilters(mutable);

        String cacheKey = cacheKey("list:" + page + ":" + size + ":" + sortParam + ":" + filterKey(mutable));
        if (expandFields.isEmpty() && selectedFields.isEmpty()) {
            Object cached = cacheManager.getFromCache(metadata, cacheKey);
            if (cached != null) {
                return ResponseEntity.ok((Map<String, Object>) cached);
            }
        }

        Pageable pageable = buildPageable(page, size, sortParam);
        Page<Map<String, Object>> result = reading(expandFields, () -> {
            Page<Object> records = customService != null
                    ? customService.list(pageable, mutable).map(e -> (Object) e)
                    : crudService.list(metadata, pageable, mutable);
            return records.map(e -> serialize(e, expandFields, selectedFields));
        });

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("data", result.getContent());
        response.put("meta", Map.of(
                "page", result.getNumber(),
                "size", result.getSize(),
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages()
        ));

        if (expandFields.isEmpty() && selectedFields.isEmpty()) {
            cacheManager.putInCache(metadata, cacheKey, response);
        }
        return ResponseEntity.ok(response);
    }

    @SuppressWarnings("unchecked")
    /** False when the application reads the records itself: only it knows which ones to count. */
    boolean hasStats() {
        return customService == null && metadata.isOperationAllowed(CrudOperation.LIST);
    }

    /** Figures about the records of the same list. */
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> stats(Map<String, String> params) {
        if (!hasStats()) throw methodNotAllowed();
        Map<String, String> filters = new HashMap<>(params);
        StatsPlan plan = StatsPlan.take(metadata, filters);
        RESERVED_PARAMS.forEach(filters::remove);
        checkFilters(filters);

        String cacheKey = cacheKey("stats:" + plan + ":" + filterKey(filters));
        Object cached = cacheManager.getFromCache(metadata, cacheKey);
        if (cached != null) return ResponseEntity.ok((Map<String, Object>) cached);
        Map<String, Object> answer = crudService.figures(metadata, filters, plan);
        cacheManager.putInCache(metadata, cacheKey, answer);
        return ResponseEntity.ok(answer);
    }

    public ResponseEntity<Map<String, Object>> getById(Object id, Map<String, String> params) {
        if (!metadata.isOperationAllowed(CrudOperation.READ)) {
            throw methodNotAllowed();
        }
        Set<String> expandFields = parseExpand(params != null ? params.get("expand") : null);
        Set<String> selectedFields = parseFields(params != null ? params.get("fields") : null);

        if (expandFields.isEmpty() && selectedFields.isEmpty()) {
            String cacheKey = cacheKey("id:" + id);
            Object cached = cacheManager.getFromCache(metadata, cacheKey);
            if (cached != null) {
                return ResponseEntity.ok((Map<String, Object>) cached);
            }
        }

        Map<String, Object> response = Map.of("data", reading(expandFields,
                () -> serialize(find(id).orElseThrow(this::notFound), expandFields, selectedFields)));
        if (expandFields.isEmpty() && selectedFields.isEmpty()) {
            cacheManager.putInCache(metadata, cacheKey("id:" + id), response);
        }
        return ResponseEntity.ok(response);
    }

    public ResponseEntity<Map<String, Object>> create(Map<String, Object> body) {
        if (!metadata.isOperationAllowed(CrudOperation.CREATE)) {
            throw methodNotAllowed();
        }
        Object created = createOne(body);
        cacheManager.evict(metadata);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("data", serialize(created, Set.of(), Set.of())));
    }

    public ResponseEntity<Map<String, Object>> update(Object id, Map<String, Object> body) {
        if (!metadata.isOperationAllowed(CrudOperation.UPDATE)) {
            throw methodNotAllowed();
        }
        Optional<Object> updated = updateOne(id, body);
        cacheManager.evict(metadata);
        return ResponseEntity.ok(Map.of("data",
                serialize(updated.orElseThrow(this::notFound), Set.of(), Set.of())));
    }

    public ResponseEntity<?> delete(Object id) {
        if (!metadata.isOperationAllowed(CrudOperation.DELETE)) {
            throw methodNotAllowed();
        }
        boolean deleted = deleteOne(id);
        cacheManager.evict(metadata);
        if (!deleted) throw notFound();
        return ResponseEntity.noContent().build();
    }

    public ResponseEntity<?> restore(Object id) {
        if (!metadata.softDelete()) {
            throw new FlashApiException(ErrorCode.FEATURE_DISABLED, "Restore", metadata.entityName());
        }
        if (metadata.isPartitioned() && crudService.findIncludingDeleted(metadata, id).isEmpty()) {
            throw notFound();
        }
        requireOwner(() -> crudService.findIncludingDeleted(metadata, id));
        boolean restored = writeService != null
                ? crudService.restore(metadata, writeService, id)
                : crudService.restore(metadata, id);
        cacheManager.evict(metadata);
        if (!restored) throw notFound();
        return ResponseEntity.noContent().build();
    }

    public ResponseEntity<Map<String, Object>> history(Object id) {
        if (!metadata.auditEnabled()) {
            throw new FlashApiException(ErrorCode.FEATURE_DISABLED, "History", metadata.entityName());
        }
        Optional<Object> entity = crudService.findIncludingDeleted(metadata, id);
        // a purged record can no longer be checked against a tenant, and audit rows hold primary keys
        if (entity.isEmpty() && (metadata.isPartitioned() || metadata.hasCustomLookupField())) {
            throw notFound();
        }
        Object key = entity.map(e -> crudService.extractPrimaryKey(metadata, e)).orElse(id);
        var entries = crudService.getHistory(metadata, key);
        return ResponseEntity.ok(Map.of("data", formatAuditHistory(entries)));
    }

    private List<Map<String, Object>> formatAuditHistory(List<?> rawEntries) {
        record GroupKey(String action, String timestamp, String performedBy, String via) {}
        Map<GroupKey, Map<String, Map<String, Object>>> grouped = new LinkedHashMap<>();
        List<Map<String, Object>> simpleEntries = new ArrayList<>();

        for (Object raw : rawEntries) {
            if (!(raw instanceof io.github.hackermanme.flashapi.audit.AuditEntry entry)) continue;
            String action = entry.getAction().name();
            String ts = entry.getTimestamp().toString();
            String user = entry.getPerformedBy();
            String via = AuditOrigin.via(entry);

            if (entry.getField() == null) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("action", action);
                item.put("entityType", entry.getEntityType());
                item.put("entityId", entry.getEntityId());
                item.put("timestamp", ts);
                item.put("performedBy", user);
                item.put("via", via);
                item.put("changes", null);
                simpleEntries.add(item);
            } else {
                GroupKey key = new GroupKey(action, ts, user, via);
                grouped.computeIfAbsent(key, k -> new LinkedHashMap<>())
                        .put(entry.getField(), change(entry.getOldValue(), entry.getNewValue()));
            }
        }

        List<Map<String, Object>> result = new ArrayList<>(simpleEntries);
        for (var e : grouped.entrySet()) {
            GroupKey key = e.getKey();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("action", key.action());
            item.put("entityType", metadata.entityName());
            item.put("entityId", rawEntries.isEmpty() ? "" :
                    ((io.github.hackermanme.flashapi.audit.AuditEntry) rawEntries.get(0)).getEntityId());
            item.put("timestamp", key.timestamp());
            item.put("performedBy", key.performedBy());
            item.put("via", key.via());
            item.put("changes", e.getValue());
            result.add(item);
        }

        result.sort((a, b) -> ((String) b.get("timestamp")).compareTo((String) a.get("timestamp")));
        return result;
    }

    private Map<String, Object> change(String from, String to) {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("from", from);
        change.put("to", to);
        return change;
    }

    @SuppressWarnings("unchecked")
    public ResponseEntity<?> bulkCreate(Object body) {
        if (!metadata.isOperationAllowed(CrudOperation.CREATE)) {
            throw methodNotAllowed();
        }
        List<Map<String, Object>> items = validateBulkBody(body);
        BulkResponse result = bulkHandler.bulkCreate(metadata, items, this::createOne);
        cacheManager.evict(metadata);
        return ResponseEntity.status(HttpStatus.CREATED).body(formatBulkResponse(result));
    }

    @SuppressWarnings("unchecked")
    public ResponseEntity<?> bulkUpdate(Object body) {
        if (!metadata.isOperationAllowed(CrudOperation.UPDATE)) {
            throw methodNotAllowed();
        }
        List<Map<String, Object>> items = validateBulkBody(body);
        BulkResponse result = bulkHandler.bulkUpdate(metadata, items,
                (id, data) -> {
                    requireOwner(id);
                    return updateOne(id, data);
                });
        cacheManager.evict(metadata);
        return ResponseEntity.ok(formatBulkResponse(result));
    }

    @SuppressWarnings("unchecked")
    public ResponseEntity<?> bulkDelete(Object body) {
        if (!metadata.isOperationAllowed(CrudOperation.DELETE)) {
            throw methodNotAllowed();
        }
        if (!(body instanceof List<?> ids)) {
            throw new FlashApiException(ErrorCode.LIST_EXPECTED);
        }
        BulkResponse result = bulkHandler.bulkDelete(metadata, (List<Object>) ids,
                id -> {
                    requireOwner(id);
                    return deleteOne(id);
                });
        cacheManager.evict(metadata);
        return ResponseEntity.ok(formatBulkResponse(result, List.of()));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> validateBulkBody(Object body) {
        if (!(body instanceof List<?> list) || list.isEmpty() || !list.stream().allMatch(Map.class::isInstance)) {
            throw new FlashApiException(ErrorCode.LIST_EXPECTED);
        }
        return (List<Map<String, Object>>) body;
    }

    private Map<String, Object> formatBulkResponse(BulkResponse result) {
        return formatBulkResponse(result, result.results().stream()
                .map(BulkResult::data).filter(Objects::nonNull).toList());
    }

    private Map<String, Object> formatBulkResponse(BulkResponse result, List<Map<String, Object>> data) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("data", data);
        if (result.failed() > 0) {
            response.put("errors", result.results().stream().filter(item -> item.error() != null).map(item -> {
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("index", item.index());
                error.put("code", item.error().code());
                error.put("message", item.error().message());
                if (!item.error().details().isEmpty()) error.put("details", item.error().details());
                return error;
            }).toList());
        }
        response.put("meta", Map.of("total", result.success() + result.failed(),
                "succeeded", result.success(), "failed", result.failed()));
        return response;
    }

    /** Null when the file has been sent, otherwise the response to send. */
    public ResponseEntity<?> export(Map<String, String> params, HttpServletResponse response) throws IOException {
        if (!metadata.isOperationAllowed(CrudOperation.LIST)) {
            throw methodNotAllowed();
        }

        Map<String, String> mutable = new HashMap<>(params);
        String formatParam = mutable.remove("format");
        ExportFormat format = ExportFormat.require(formatParam);

        boolean reimportable = "true".equals(mutable.remove("reimportable"));
        if (reimportable && !metadata.importable()) {
            throw new FlashApiException(ErrorCode.FEATURE_DISABLED, "Import", metadata.entityName());
        }
        List<ExportColumn<Object>> columns = selectColumns(mutable.remove("fields"),
                reimportable ? reimportableColumns()
                        : metadata.exportableFields().stream().map(ExportHandler::column).toList());
        Sort sort = parseSort(mutable.remove("sort"));
        RESERVED_PARAMS.forEach(mutable::remove);

        checkFilters(mutable);
        String actor = securityEvaluator != null ? securityEvaluator.currentActor() : null;
        return exportHandler.export(metadata, columns, format, mutable, rows(mutable, sort), actor, response);
    }

    /** The columns asked for, in that order. The key of a relation (categoryId) is given only when asked for. */
    private List<ExportColumn<Object>> selectColumns(String fields, List<ExportColumn<Object>> columns) {
        if (fields == null || fields.isBlank()) return columns;
        Map<String, ExportColumn<Object>> available = new LinkedHashMap<>();
        columns.forEach(column -> available.put(column.name(), column));
        for (ManyToOneDescriptor relation : metadata.manyToOneDescriptors()) {
            if (!isExportable(relation.relationField())) continue;
            available.putIfAbsent(relation.fkFieldName(),
                    ExportColumn.code(relation.fkFieldName(), row -> crudService.relatedId(relation, row)));
        }
        List<ExportColumn<Object>> selected = Arrays.stream(fields.split(","))
                .map(String::trim).distinct().map(available::get).filter(Objects::nonNull).toList();
        if (selected.isEmpty()) {
            throw new FlashApiException(ErrorCode.INVALID_PARAMETER, "fields", String.join(", ", available.keySet()));
        }
        return selected;
    }

    private static boolean isExportable(java.lang.reflect.Field field) {
        return !field.isAnnotationPresent(FlashHidden.class) && !field.isAnnotationPresent(FlashWriteOnly.class)
                && !field.isAnnotationPresent(FlashExportExclude.class);
    }

    /** What users may give when they create a record; the tenant and the current user are filled in for them. */
    private List<ImportColumn> importColumns() {
        List<ImportColumn> columns = new ArrayList<>();
        for (FieldMetadata field : metadata.creatableFields()) {
            if (ValueConverter.supports(field.type()) && !field.name().equals(metadata.tenantField())
                    && !field.name().equals(metadata.currentUserFieldName())) {
                columns.add(new ImportColumn(field.name(), field.type()));
            }
        }
        for (ManyToOneDescriptor relation : metadata.manyToOneDescriptors()) {
            if (ValueConverter.supports(relation.targetIdType())
                    && !relation.relationField().getName().equals(metadata.currentUserFieldName())) {
                columns.add(new ImportColumn(relation.fkFieldName(), relation.targetIdType()));
            }
        }
        return columns;
    }

    /** The import columns a reader may see, in a form the import understands. */
    private List<ExportColumn<Object>> reimportableColumns() {
        List<ExportColumn<Object>> columns = new ArrayList<>();
        for (ImportColumn column : importColumns()) {
            ManyToOneDescriptor relation = metadata.manyToOneByFkName().get(column.name());
            FieldMetadata field = metadata.fieldsByName().get(column.name());
            if (field == null) {
                columns.add(ExportColumn.code(column.name(), row -> crudService.relatedId(relation, row)));
            } else if (field.isVisibleInExport()) {
                ExportColumn<Object> plain = ExportHandler.column(field);
                // as text, dates come back exactly as they were
                columns.add(field.type().isEnum() ? ExportColumn.code(column.name(),
                        row -> plain.value().apply(row) instanceof Enum<?> value ? value.name() : null)
                        : plain.type() == ExportColumn.Type.DATE ? ExportColumn.code(column.name(),
                        row -> Objects.toString(plain.value().apply(row), null)) : plain);
            }
        }
        return columns;
    }

    ImportDataset importDataset() {
        List<ImportColumn> columns = importColumns();
        return new ImportDataset() {
            @Override
            public String id() {
                return metadata.path();
            }

            @Override
            public String permission() {
                throw new UnsupportedOperationException("Entities have their own security rules");
            }

            @Override
            public List<ImportColumn> columns() {
                return columns;
            }

            @Override
            public void importRow(Map<String, Object> row) {
                createOne(row);
            }
        };
    }

    void evictCache() {
        cacheManager.evict(metadata);
    }

    /** Its rows are written once the service has closed its session. */
    private Page<?> exportPage(Pageable pageable, Map<String, String> filters) {
        return reading(Set.of(), () -> {
            Page<Object> page = customService.list(pageable, filters);
            if (readsLater) page.forEach(row -> EntityFields.values(metadata.exportableFields(), row));
            return page;
        });
    }

    private RowSource<Object> rows(Map<String, String> filters, Sort sort) {
        if (customService != null) return new PagedRows(this::exportPage, filters, sort);
        return new RowSource<>() {
            @Override
            public long count() {
                return crudService.count(metadata, filters);
            }

            @Override
            public void read(Reader<Object> reader) throws IOException {
                crudService.readRows(metadata, filters, sort, reader);
            }
        };
    }

    public EntityMetadata getMetadata() {
        return metadata;
    }

    private void checkFilters(Map<String, String> filters) {
        if (strictFilters) requireKnownFilters(filters.keySet());
        for (String key : List.copyOf(filters.keySet())) {
            if (relationExpander.canFilter(metadata, key)) continue;
            if (strictFilters) throw new FlashApiException(ErrorCode.UNSUPPORTED_FILTER, key).on(key);
            filters.remove(key);
        }
    }

    void requireKnownFilters(Set<String> names) {
        // a custom read service may know filters that are not attributes
        if (customService == null) crudService.requireKnownFilters(metadata, names);
    }

    private <R> R reading(Set<String> expandFields, Supplier<R> read) {
        return expandFields.isEmpty() && !readsLater ? read.get() : crudService.withRelations(read);
    }

    private Map<String, Object> serialize(Object entity, Set<String> expandFields, Set<String> selectedFields) {
        if (expandFields != null && !expandFields.isEmpty() && metadata.hasRelations()) {
            Map<String, Object> expanded = relationExpander.serialize(metadata, entity, expandFields);
            if (selectedFields != null && !selectedFields.isEmpty()) {
                return filterFields(expanded, selectedFields);
            }
            return expanded;
        }

        List<FieldMetadata> fieldsToSerialize = metadata.visibleFields();
        if (selectedFields != null && !selectedFields.isEmpty()) {
            // Filter to only selected fields (already validated for security)
            fieldsToSerialize = fieldsToSerialize.stream()
                    .filter(f -> selectedFields.contains(f.name()))
                    .toList();
        }

        return EntityFields.values(fieldsToSerialize, entity);
    }

    private Map<String, Object> filterFields(Map<String, Object> map, Set<String> selectedFields) {
        Map<String, Object> filtered = new LinkedHashMap<>();
        for (String field : selectedFields) {
            if (map.containsKey(field)) {
                filtered.put(field, map.get(field));
            }
        }
        return filtered;
    }

    private Set<String> parseFields(String fieldsParam) {
        if (fieldsParam == null || fieldsParam.isBlank()) {
            return Set.of();
        }
        Set<String> visibleFieldNames = metadata.visibleFields().stream()
                .map(FieldMetadata::name)
                .collect(java.util.stream.Collectors.toSet());

        return Arrays.stream(fieldsParam.split(","))
                .map(String::trim)
                .filter(f -> !f.isEmpty())
                .filter(visibleFieldNames::contains) // SECURITY: only allow visible fields
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private Set<String> parseExpand(String expandParam) {
        if (expandParam == null || expandParam.isBlank()) return Set.of();
        return new LinkedHashSet<>(Arrays.asList(expandParam.split(",")));
    }

    private Pageable buildPageable(int page, int size, String sortParam) {
        return PageRequest.of(page, size, parseSort(sortParam));
    }

    private static Sort parseSort(String sortParam) {
        if (sortParam == null || sortParam.isBlank()) return Sort.unsorted();
        String[] parts = sortParam.split(",", 2);
        String field = parts[0].trim();
        Sort.Direction dir = (parts.length > 1 && "desc".equalsIgnoreCase(parts[1].trim()))
                ? Sort.Direction.DESC : Sort.Direction.ASC;
        return Sort.by(dir, field);
    }

    private int extractInt(String value, int defaultValue) {
        if (value == null || value.isBlank()) return defaultValue;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private FlashApiException methodNotAllowed() {
        return new FlashApiException(ErrorCode.OPERATION_NOT_ALLOWED, metadata.entityName());
    }
}
