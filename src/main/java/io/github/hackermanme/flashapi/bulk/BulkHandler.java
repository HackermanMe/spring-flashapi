package io.github.hackermanme.flashapi.bulk;

import io.github.hackermanme.flashapi.registry.EntityFields;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.service.ValueConverter;
import io.github.hackermanme.flashapi.dashboard.MetricsCollector;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

public final class BulkHandler {

    private static final Logger log = LoggerFactory.getLogger(BulkHandler.class);

    private final int maxItems;
    private final ErrorMessages errors;
    private volatile MetricsCollector metricsCollector;

    // write operations are passed in, so bulk follows the same rules as single-item requests
    public BulkHandler(int maxItems, ErrorMessages errors) {
        this.maxItems = maxItems;
        this.errors = errors;
    }

    public void setMetricsCollector(MetricsCollector metricsCollector) {
        this.metricsCollector = metricsCollector;
    }

    public BulkResponse bulkCreate(EntityMetadata meta, List<Map<String, Object>> items,
                                   Function<Map<String, Object>, Object> create) {
        validateSize(items);
        List<BulkResult> results = new ArrayList<>(items.size());

        for (int i = 0; i < items.size(); i++) {
            try {
                Object created = create.apply(items.get(i));
                results.add(BulkResult.success(i, "created", serialize(meta, created)));
            } catch (Exception e) {
                results.add(BulkResult.failure(i, errors.explain(e)));
            }
        }

        log.info("FlashAPI: bulk create {} - {}/{} succeeded",
                meta.entityName(), results.stream().filter(r -> r.error() == null).count(), items.size());
        recordBulk(meta.entityName());
        return BulkResponse.from(results);
    }

    public BulkResponse bulkUpdate(EntityMetadata meta, List<Map<String, Object>> items,
                                   BiFunction<Object, Map<String, Object>, Optional<Object>> update) {
        validateSize(items);
        List<BulkResult> results = new ArrayList<>(items.size());
        String identifierField = meta.hasCustomLookupField() ? meta.lookupFieldName() : meta.idFieldName();

        for (int i = 0; i < items.size(); i++) {
            try {
                Map<String, Object> item = items.get(i);
                Object id = extractIdentifier(meta, item);
                if (id == null) {
                    results.add(BulkResult.failure(i, errors.explain(
                            new FlashApiException(ErrorCode.IDENTIFIER_REQUIRED, identifierField))));
                    continue;
                }

                Map<String, Object> data = new HashMap<>(item);
                data.remove(identifierField);

                Optional<Object> updated = update.apply(id, data);
                if (updated.isPresent()) {
                    results.add(BulkResult.success(i, "updated", serialize(meta, updated.get())));
                } else {
                    results.add(notFound(i, meta));
                }
            } catch (Exception e) {
                results.add(BulkResult.failure(i, errors.explain(e)));
            }
        }

        log.info("FlashAPI: bulk update {} - {}/{} succeeded",
                meta.entityName(), results.stream().filter(r -> r.error() == null).count(), items.size());
        recordBulk(meta.entityName());
        return BulkResponse.from(results);
    }

    public BulkResponse bulkDelete(EntityMetadata meta, List<Object> ids, Predicate<Object> delete) {
        validateSize(ids);
        List<BulkResult> results = new ArrayList<>(ids.size());
        String identifierField = meta.hasCustomLookupField() ? meta.lookupFieldName() : meta.idFieldName();

        for (int i = 0; i < ids.size(); i++) {
            try {
                Object id = coerceIdentifier(meta, ids.get(i));
                boolean deleted = delete.test(id);
                if (deleted) {
                    results.add(BulkResult.success(i, "deleted", Map.of(identifierField, id)));
                } else {
                    results.add(notFound(i, meta));
                }
            } catch (Exception e) {
                results.add(BulkResult.failure(i, errors.explain(e)));
            }
        }

        log.info("FlashAPI: bulk delete {} - {}/{} succeeded",
                meta.entityName(), results.stream().filter(r -> r.error() == null).count(), ids.size());
        recordBulk(meta.entityName());
        return BulkResponse.from(results);
    }

    private void recordBulk(String entityName) {
        MetricsCollector mc = this.metricsCollector;
        if (mc != null) {
            mc.recordOperation(entityName, "BULK");
        }
    }

    private void validateSize(List<?> items) {
        if (maxItems > 0 && items.size() > maxItems) {
            throw new FlashApiException(ErrorCode.TOO_MANY_ITEMS, maxItems, items.size());
        }
    }

    private Object extractIdentifier(EntityMetadata meta, Map<String, Object> item) {
        String field = meta.hasCustomLookupField() ? meta.lookupFieldName() : meta.idFieldName();
        Object raw = item.get(field);
        if (raw == null) return null;
        return coerceIdentifier(meta, raw);
    }

    private Object coerceIdentifier(EntityMetadata meta, Object raw) {
        if (raw == null) return null;
        Class<?> type = meta.hasCustomLookupField() ? meta.lookupFieldType() : meta.idType();
        if (type.isInstance(raw)) return raw;
        return ValueConverter.convert(raw.toString(), type);
    }

    private Map<String, Object> serialize(EntityMetadata meta, Object entity) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (FieldMetadata field : meta.visibleFields()) {
            try {
                map.put(field.name(), EntityFields.read(field.javaField(), entity));
            } catch (IllegalAccessException e) {
                map.put(field.name(), null);
            }
        }
        return map;
    }

    private BulkResult notFound(int index, EntityMetadata meta) {
        return BulkResult.failure(index, errors.explain(new FlashApiException(ErrorCode.NOT_FOUND, meta.entityName())));
    }
}
