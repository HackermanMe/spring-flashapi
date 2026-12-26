package io.github.hackermanme.flashapi.service;

import io.github.hackermanme.flashapi.cache.FlashCacheManager;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.tenant.OwnerContext;
import io.github.hackermanme.flashapi.tenant.ScopeContext;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The generated operations, for your own controllers, services and jobs. Inject it to read and write
 * a {@code @FlashEntity} with everything its attributes enable: hooks, audit, counters, soft delete,
 * webhooks, events and cache, inside the caller's tenant and data scope.
 *
 * <p>It never calls a {@code @FlashService}, so that such a service can itself rely on it. It does not
 * check permissions either: on a route, {@code @FlashRoute} does.
 *
 * <p>{@code data} has the form and the limits of a request body: read-only attributes are ignored and
 * passwords are hashed. Attributes that only the application may set go in the {@code adjust} function.
 */
public final class FlashOperations {

    private final GenericCrudService crudService;
    private final FlashCacheManager cacheManager;

    public FlashOperations(GenericCrudService crudService, FlashCacheManager cacheManager) {
        this.crudService = crudService;
        this.cacheManager = cacheManager;
    }

    public <T> Page<T> list(Class<T> entity, Pageable pageable, Map<String, String> filters) {
        return crudService.list(metadata(entity), pageable, filters).map(entity::cast);
    }

    /**
     * How many records match, with their sums, averages, smallest and largest values, per group.
     *
     * @param query the parameters of the {@code /stats} route: {@code groupBy}, {@code metrics}, {@code sort},
     *              {@code size}, {@code search} and the filters
     * @return {@code data}, one map per group, and {@code meta}
     */
    public Map<String, Object> stats(Class<?> entity, Map<String, String> query) {
        EntityMetadata meta = metadata(entity);
        Map<String, String> filters = new HashMap<>(query);
        StatsPlan plan = StatsPlan.take(meta, filters);
        crudService.requireKnownFilters(meta, filters.keySet());
        return crudService.figures(meta, filters, plan);
    }

    public <T> Optional<T> find(Class<T> entity, Object id) {
        EntityMetadata meta = metadata(entity);
        return crudService.findById(meta, ValueConverter.identifier(meta, id)).map(entity::cast);
    }

    public <T> T create(Class<T> entity, Map<String, Object> data) {
        return create(entity, data, record -> { });
    }

    /** @param adjust sets what clients may not send, before the record is saved */
    public <T> T create(Class<T> entity, Map<String, Object> data, Consumer<? super T> adjust) {
        EntityMetadata meta = metadata(entity);
        T created = entity.cast(crudService.create(meta, data, record -> adjust.accept(entity.cast(record))));
        evictCache(meta);
        return created;
    }

    /** @throws FlashApiException {@code NOT_FOUND} when the caller has no such record */
    public <T> T update(Class<T> entity, Object id, Map<String, Object> data) {
        return update(entity, id, data, record -> { });
    }

    /**
     * @param adjust changes what clients may not send, before the record is saved
     * @throws FlashApiException {@code NOT_FOUND} when the caller has no such record
     */
    public <T> T update(Class<T> entity, Object id, Map<String, Object> data, Consumer<? super T> adjust) {
        EntityMetadata meta = metadata(entity);
        T updated = crudService.update(meta, ValueConverter.identifier(meta, id), data,
                        record -> adjust.accept(entity.cast(record)))
                .map(entity::cast).orElseThrow(() -> notFound(meta));
        evictCache(meta);
        return updated;
    }

    /** @throws FlashApiException {@code NOT_FOUND} when the caller has no such record */
    public void delete(Class<?> entity, Object id) {
        EntityMetadata meta = metadata(entity);
        if (!crudService.delete(meta, ValueConverter.identifier(meta, id))) throw notFound(meta);
        evictCache(meta);
    }

    /** @throws FlashApiException {@code NOT_FOUND} when the caller has no such deleted record */
    public void restore(Class<?> entity, Object id) {
        EntityMetadata meta = metadata(entity);
        if (!crudService.restore(meta, ValueConverter.identifier(meta, id))) throw notFound(meta);
        evictCache(meta);
    }

    private EntityMetadata metadata(Class<?> entity) {
        EntityMetadata meta = crudService.metadata(entity);
        // without a tenant the generated queries cover every tenant: right for a job, a leak for a request
        if (RequestContextHolder.getRequestAttributes() != null
                && (meta.isMultiTenant() && TenantContext.get() == null
                || meta.isScoped() && ScopeContext.get() == null
                || meta.ownerReads() && OwnerContext.get() == null)) {
            throw new IllegalStateException("FlashAPI: " + meta.entityName() + " is split by tenant, data scope or owner, and "
                    + "this request has none. Annotate the controller method with @FlashRoute");
        }
        return meta;
    }

    /** Once committed: until then a reader would put the old state back in the cache. */
    private void evictCache(EntityMetadata meta) {
        GenericCrudService.afterCommit(() -> cacheManager.evict(meta));
    }

    private static FlashApiException notFound(EntityMetadata meta) {
        return new FlashApiException(ErrorCode.NOT_FOUND, meta.entityName());
    }
}
