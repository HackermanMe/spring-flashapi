package io.github.hackermanme.flashapi.service;

import io.github.hackermanme.flashapi.registry.EntityFields;
import org.springframework.core.NativeDetector;
import io.github.hackermanme.flashapi.security.CurrentAuthentication;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.audit.AuditService;
import io.github.hackermanme.flashapi.counter.CounterRegistry;
import io.github.hackermanme.flashapi.dashboard.MetricsCollector;
import io.github.hackermanme.flashapi.export.RowSource;
import io.github.hackermanme.flashapi.hooks.*;
import io.github.hackermanme.flashapi.security.FlashPrincipalResolver;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.ManyToOneDescriptor;
import io.github.hackermanme.flashapi.registry.RelationMetadata;
import io.github.hackermanme.flashapi.softdelete.SoftDeleteHandler;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.tenant.TenantHandler;
import io.github.hackermanme.flashapi.webhook.WebhookDispatcher;
import jakarta.persistence.Column;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;
import jakarta.persistence.metamodel.SingularAttribute;
import org.hibernate.Session;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.annotation.Annotation;
import java.time.temporal.TemporalAccessor;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Generic CRUD service using JPA Criteria API.
 * Integrates audit logging and soft delete transparently.
 * No reflection at query time - field metadata is pre-computed.
 */
public class GenericCrudService {

    private static final Logger log = LoggerFactory.getLogger(GenericCrudService.class);
    private static final int READ_BATCH_SIZE = 500;
    private static final int RELATION_BATCH_SIZE = 100;

    private final EntityManager entityManager;
    private final AuditService auditService;
    private final SoftDeleteHandler softDeleteHandler;
    private final TenantHandler tenantHandler;
    private final WebhookDispatcher webhookDispatcher;
    private final HookRegistry hookRegistry;
    private volatile MetricsCollector metricsCollector;
    private volatile FlashEventBroadcaster eventBroadcaster;
    private volatile CounterRegistry counterRegistry;
    private volatile FlashPrincipalResolver principalResolver;

    public GenericCrudService(EntityManager entityManager, AuditService auditService,
                              SoftDeleteHandler softDeleteHandler, TenantHandler tenantHandler,
                              WebhookDispatcher webhookDispatcher, HookRegistry hookRegistry) {
        this.entityManager = entityManager;
        this.auditService = auditService;
        this.softDeleteHandler = softDeleteHandler;
        this.tenantHandler = tenantHandler;
        this.webhookDispatcher = webhookDispatcher;
        this.hookRegistry = hookRegistry;
    }

    private volatile Map<Class<?>, EntityMetadata> entities = Map.of();

    public void setEntities(List<EntityMetadata> all) {
        Map<Class<?>, EntityMetadata> byClass = new HashMap<>();
        all.forEach(m -> byClass.put(m.entityClass(), m));
        this.entities = byClass;
    }

    public void setMetricsCollector(MetricsCollector metricsCollector) {
        this.metricsCollector = metricsCollector;
    }

    public void setEventBroadcaster(FlashEventBroadcaster broadcaster) {
        this.eventBroadcaster = broadcaster;
    }

    public void setCounterRegistry(CounterRegistry counterRegistry) {
        this.counterRegistry = counterRegistry;
    }

    public void setPrincipalResolver(FlashPrincipalResolver resolver) {
        this.principalResolver = resolver;
    }

    private void broadcastEvent(EntityMetadata meta, String action, Object entity) {
        var broadcaster = this.eventBroadcaster;
        if (broadcaster == null || !meta.websocketEnabled()) return;
        String eventType = switch (action) {
            case "CREATE" -> "ENTITY_CREATED";
            case "UPDATE" -> "ENTITY_UPDATED";
            case "DELETE" -> "ENTITY_DELETED";
            case "RESTORE" -> "ENTITY_RESTORED";
            default -> null;
        };
        if (eventType == null) return;
        Map<String, Object> data = serialize(meta, entity);
        Object owner = meta.ownerReads() ? tenantHandler.ownerOf(meta, entity) : null;
        broadcaster.broadcast(meta.entityName(), eventType, data, owner == null ? null : owner.toString());
    }

    private void publish(EntityMetadata meta, String event, Object entity) {
        if (!"DELETE".equals(event)) load(meta, entity);
        markAnnounced(meta, event, entity);
        afterCommit(() -> {
            webhookDispatcher.dispatch(meta, event, entity);
            broadcastEvent(meta, event, entity);
        });
    }

    /** The answer, the webhooks and the events read the record after the commit: too late to load its lists. */
    private static void load(EntityMetadata meta, Object entity) {
        EntityFields.values(meta.visibleFields(), entity);
    }

    /** Same, while the lists are still in the database. */
    private void loadBeforeDelete(EntityMetadata meta, Object entity) {
        if (meta.webhookEnabled() || eventBroadcaster != null && meta.websocketEnabled()) load(meta, entity);
    }

    /** Outside listeners must never hear about a change that is then rolled back. */
    static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        String tenant = TenantContext.get();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                String previous = TenantContext.get();
                TenantContext.set(tenant);
                try {
                    action.run();
                } finally {
                    TenantContext.set(previous);
                }
            }
        });
    }

    private final ThreadLocal<Boolean> rehearsing = new ThreadLocal<>();

    /**
     * Runs generated writes, with every check down to the database, then undoes them. The hooks of the
     * application are not called, since nobody can undo what they do; webhooks and events wait for a
     * commit that never comes.
     */
    @Transactional
    public <R> R rehearse(Supplier<R> write) {
        rehearsing.set(true);
        try {
            return write.get();
        } finally {
            rehearsing.remove();
            // the request may go on with the same session: it must read the real state again
            entityManager.clear();
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
    }

    /**
     * Reads records and then their lazy relations, with one session from end to end, even when
     * {@code spring.jpa.open-in-view} is off. A transaction around both would do too, but the service of an
     * application that writes when it reads would lose its changes in it.
     */
    public <R> R withRelations(Supplier<R> read) {
        EntityManagerFactory factory = entityManager.getEntityManagerFactory();
        if (TransactionSynchronizationManager.hasResource(factory)) return inBatches(read);
        EntityManager session = factory.createEntityManager();
        TransactionSynchronizationManager.bindResource(factory, new EntityManagerHolder(session));
        try {
            return inBatches(read);
        } finally {
            TransactionSynchronizationManager.unbindResource(factory);
            EntityManagerFactoryUtils.closeEntityManager(session);
        }
    }

    /** Hibernate loads a relation for many records at a time, instead of one query for each. */
    private <R> R inBatches(Supplier<R> read) {
        Session session = entityManager.unwrap(Session.class);
        int configured = session.getFetchBatchSize();
        if (configured > 1) return read.get();
        session.setFetchBatchSize(RELATION_BATCH_SIZE);
        try {
            return read.get();
        } finally {
            session.setFetchBatchSize(configured);
        }
    }

    private void runHooks(Class<? extends Annotation> type, Object entity, HttpServletRequest request) {
        if (rehearsing.get() == null) hookRegistry.invokeHooks(type, entity, request);
    }

    private void recordMetric(String entityName, String operation) {
        if (metricsCollector != null && rehearsing.get() == null) metricsCollector.recordOperation(entityName, operation);
    }

    private void recordMetric(String entityName, String operation, String entityId) {
        if (metricsCollector != null) metricsCollector.recordOperation(entityName, operation, entityId);
    }

    private HttpServletRequest getCurrentRequest() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attrs != null ? attrs.getRequest() : null;
    }

    @Transactional(readOnly = true)
    public Page<Object> list(EntityMetadata meta, Pageable pageable, Map<String, String> filters) {
        long total = count(meta, filters);
        // JPA counts rows with an int: past it, the cast would come back to the first pages
        if (pageable.getOffset() > Integer.MAX_VALUE) return new PageImpl<>(List.of(), pageable, total);
        TypedQuery<Object> typed = rowsQuery(meta, filters, pageable.getSort());
        typed.setFirstResult((int) pageable.getOffset());
        typed.setMaxResults(pageable.getPageSize());

        recordMetric(meta.entityName(), filters.containsKey("search") ? "SEARCH" : "READ");
        return new PageImpl<>(typed.getResultList(), pageable, total);
    }

    @Transactional(readOnly = true)
    public long count(EntityMetadata meta, Map<String, String> filters) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<?> root = query.from(meta.resolvedEntityClass());
        query.select(cb.count(root));
        restrict(cb, query, root, meta, filters);
        return entityManager.createQuery(query).getSingleResult();
    }

    /** {@code {"data": [{"group", "count", "sum": {...}}], "meta": {"total", "truncated"}}} */
    @Transactional(readOnly = true)
    public Map<String, Object> figures(EntityMetadata meta, Map<String, String> filters, StatsPlan plan) {
        List<Object[]> rows = stats(meta, filters, plan);
        boolean truncated = rows.size() > plan.limit();
        long total = truncated ? count(meta, filters) : rows.stream().mapToLong(row -> (Long) row[1]).sum();
        List<Map<String, Object>> data = new ArrayList<>();
        for (Object[] row : truncated ? rows.subList(0, plan.limit()) : rows) {
            Map<String, Object> shown = new LinkedHashMap<>();
            if (plan.group() != null) shown.put("group", row[0]);
            shown.put("count", row[1]);
            for (int i = 0; i < plan.metrics().size(); i++) {
                StatsPlan.Metric metric = plan.metrics().get(i);
                @SuppressWarnings("unchecked")
                var values = (Map<String, Object>) shown.computeIfAbsent(metric.functionName(), f -> new LinkedHashMap<>());
                values.put(metric.field().name(), row[i + 2]);
            }
            data.add(shown);
        }
        if (plan.latest()) {
            // in the order of time, what has no date still at the end
            int dated = !data.isEmpty() && data.get(data.size() - 1).get("group") == null ? data.size() - 1 : data.size();
            Collections.reverse(data.subList(0, dated));
        }
        return Map.of("data", data, "meta", Map.of("total", total, "truncated", truncated));
    }

    /** One row per group: its value, how many records, then the metrics. One more than the limit when there are more. */
    private List<Object[]> stats(EntityMetadata meta, Map<String, String> filters, StatsPlan plan) {
        var cb = (HibernateCriteriaBuilder) entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<?> root = query.from(meta.resolvedEntityClass());
        restrict(cb, query, root, meta, filters);

        List<Expression<?>> groups = groups(cb, root, plan);
        List<Expression<?>> figures = new ArrayList<>(List.of(cb.count(root)));
        plan.metrics().forEach(metric -> figures.add(figure(cb, root, metric)));
        query.multiselect(Stream.concat(groups.stream(), figures.stream()).toArray(Selection<?>[]::new));
        if (!groups.isEmpty()) {
            List<Order> orders = new ArrayList<>();
            if (plan.order() > 0) orders.add(emptyLast(cb, figures.get(plan.order() - 1), plan.descending()));
            for (Expression<?> group : groups) orders.add(emptyLast(cb, group, plan.order() == 0 && plan.descending()));
            query.groupBy(groups.toArray(Expression<?>[]::new)).orderBy(orders);
        }
        TypedQuery<Tuple> typed = entityManager.createQuery(query);
        if (!groups.isEmpty()) typed.setMaxResults(plan.limit() + 1);
        recordMetric(meta.entityName(), "READ");
        return typed.getResultList().stream().map(row -> {
            Object[] all = row.toArray();
            Object[] shown = new Object[1 + figures.size()];
            if (!groups.isEmpty()) shown[0] = plan.unit() == null ? all[0] : dateLabel(all, groups.size());
            System.arraycopy(all, groups.size(), shown, 1, figures.size());
            return shown;
        }).toList();
    }

    private List<Expression<?>> groups(HibernateCriteriaBuilder cb, Root<?> root, StatsPlan plan) {
        if (plan.group() == null) return List.of();
        if (plan.relation() != null) {
            Class<?> target = EntityMetadata.resolveClass(plan.relation().targetEntity());
            String key = entityManager.getMetamodel().entity(target).getId(plan.relation().targetIdType()).getName();
            return List.of(root.get(plan.relation().relationField().getName()).get(key));
        }
        if (plan.unit() == null) return List.of(root.get(plan.group()));
        // the day of a date with a time zone is the one of the database session
        Path<TemporalAccessor> date = root.get(plan.group());
        List<Expression<?>> parts = List.of(cb.year(date), cb.month(date), cb.day(date));
        return parts.subList(0, plan.unit().ordinal() + 1);
    }

    @SuppressWarnings("unchecked")
    private static Expression<?> figure(CriteriaBuilder cb, Root<?> root, StatsPlan.Metric metric) {
        Path<?> path = root.get(metric.field().name());
        Class<?> type = ClassUtils.resolvePrimitiveIfNecessary(metric.field().type());
        return switch (metric.function()) {
            case SUM -> Set.of(Integer.class, Short.class, Byte.class).contains(type)
                    ? cb.sumAsLong((Expression<Integer>) path)
                    : type == Float.class ? cb.sumAsDouble((Expression<Float>) path) : cb.sum((Expression<Number>) path);
            case AVG -> cb.avg((Expression<Number>) path);
            case MIN -> cb.min((Expression<Number>) path);
            case MAX -> cb.max((Expression<Number>) path);
        };
    }

    /** Whatever the database prefers, what has no value comes last. */
    private static Order emptyLast(HibernateCriteriaBuilder cb, Expression<?> by, boolean descending) {
        return descending ? cb.desc(by, false) : cb.asc(by, false);
    }

    /** 2026, 2026-12 or 2026-12-24. */
    private static String dateLabel(Object[] parts, int size) {
        if (parts[0] == null) return null;
        StringBuilder label = new StringBuilder("%04d".formatted(((Number) parts[0]).intValue()));
        for (int i = 1; i < size; i++) label.append("-%02d".formatted(((Number) parts[i]).intValue()));
        return label.toString();
    }

    /** Gives every matching row to the reader, without ever holding more than a batch of them. */
    @Transactional(readOnly = true)
    public void readRows(EntityMetadata meta, Map<String, String> filters, Sort sort,
                         RowSource.Reader<Object> reader) throws IOException {
        TypedQuery<Object> query = rowsQuery(meta, filters, sort)
                .setHint("org.hibernate.fetchSize", READ_BATCH_SIZE)
                .setHint("org.hibernate.readOnly", true);
        try (Stream<Object> stream = query.getResultStream()) {
            Iterator<Object> rows = stream.iterator();
            reader.accept(new Iterator<>() {
                private int read;

                @Override
                public boolean hasNext() {
                    // the previous rows are written: forget them
                    if (read == READ_BATCH_SIZE) {
                        entityManager.clear();
                        read = 0;
                    }
                    return rows.hasNext();
                }

                @Override
                public Object next() {
                    read++;
                    return rows.next();
                }
            });
        }
        recordMetric(meta.entityName(), "READ");
    }

    private TypedQuery<Object> rowsQuery(EntityMetadata meta, Map<String, String> filters, Sort sort) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object> query = cb.createQuery(Object.class);
        Root<?> root = query.from(meta.resolvedEntityClass());
        query.select(root);
        restrict(cb, query, root, meta, filters);

        List<Order> orders = new ArrayList<>();
        sort.forEach(o -> {
            requireSortable(meta, o.getProperty());
            Path<?> p = root.get(o.getProperty());
            orders.add(o.isAscending() ? cb.asc(p) : cb.desc(p));
        });
        // without a unique last key, a row can show up on two pages and another one on none
        orders.add(cb.asc(root.get(meta.primaryKeyField().name())));
        query.orderBy(orders);
        return entityManager.createQuery(query);
    }

    private void restrict(CriteriaBuilder cb, CriteriaQuery<?> query, Root<?> root, EntityMetadata meta,
                          Map<String, String> filters) {
        Map<String, String> fieldFilters = new HashMap<>(filters);
        boolean showDeleted = "true".equalsIgnoreCase(fieldFilters.remove("deleted"));
        String searchTerm = fieldFilters.remove("search");
        List<Predicate> predicates = buildPredicates(cb, root, meta, fieldFilters, showDeleted, searchTerm);
        if (!predicates.isEmpty()) query.where(predicates.toArray(Predicate[]::new));
    }

    @Transactional(readOnly = true)
    public Optional<Object> findById(EntityMetadata meta, Object id) {
        if (meta.hasCustomLookupField()) {
            return findByLookupField(meta, id);
        }
        Object entity = entityManager.find(meta.resolvedEntityClass(), id);
        if (entity == null) return Optional.empty();
        if (!tenantHandler.belongsToCurrentTenant(meta, entity)) return Optional.empty();
        if (meta.softDelete() && softDeleteHandler.isDeleted(meta, entity)) return Optional.empty();
        return Optional.of(entity);
    }

    /** Tenant-checked lookup that also returns soft-deleted rows. */
    @Transactional(readOnly = true)
    public Optional<Object> findIncludingDeleted(EntityMetadata meta, Object id) {
        if (meta.hasCustomLookupField()) {
            return queryByLookupField(meta, id, false);
        }
        return Optional.ofNullable((Object) entityManager.find(meta.resolvedEntityClass(), id))
                .filter(entity -> tenantHandler.belongsToCurrentTenant(meta, entity));
    }

    @Transactional(readOnly = true)
    public Optional<Object> findByLookupField(EntityMetadata meta, Object lookupValue) {
        return queryByLookupField(meta, lookupValue, meta.softDelete());
    }

    private Optional<Object> queryByLookupField(EntityMetadata meta, Object lookupValue, boolean excludeDeleted) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object> query = cb.createQuery(Object.class);
        Root<?> root = query.from(meta.resolvedEntityClass());
        query.select(root);

        List<Predicate> preds = new ArrayList<>();
        preds.add(cb.equal(root.get(meta.lookupFieldName()), lookupValue));
        if (excludeDeleted) {
            preds.add(softDeleteHandler.notDeleted(cb, root));
        }
        Predicate tenant = tenantHandler.tenantPredicate(cb, root, meta);
        if (tenant != null) preds.add(tenant);
        query.where(preds.toArray(Predicate[]::new));

        return entityManager.createQuery(query).setMaxResults(1).getResultList().stream().findFirst();
    }

    /** The entity as FlashAPI knows it. */
    public EntityMetadata metadata(Class<?> entity) {
        EntityMetadata meta = entities.get(entity);
        if (meta == null) {
            throw new IllegalStateException("FlashAPI: " + entity.getName() + " is not a known @FlashEntity. "
                    + "It must be in a scanned package, and the application must have started");
        }
        return meta;
    }

    @Transactional
    public Object create(EntityMetadata meta, Map<String, Object> data) {
        return create(meta, data, instance -> { });
    }

    /** @param adjust what the application sets itself on the new record, before it is saved */
    @Transactional
    public Object create(EntityMetadata meta, Map<String, Object> data, Consumer<Object> adjust) {
        Map<String, Object> mutableData = confineCreate(meta, data);
        stripCurrentUserField(meta, mutableData);
        Object instance = instantiate(meta);
        applyFields(instance, meta.creatableFields(), mutableData, meta);
        injectCurrentUser(meta, instance);
        adjust(meta, instance, adjust);
        fillAuditFields(instance, true);

        HttpServletRequest request = getCurrentRequest();
        runHooks(FlashBeforeCreate.class, instance, request);

        save(meta, instance, () -> {
            entityManager.persist(instance);
            return instance;
        });

        runHooks(FlashAfterCreate.class, instance, request);

        updateCounters(meta, instance, true);
        auditService.logCreate(meta, instance);
        publish(meta, "CREATE", instance);
        recordMetric(meta.entityName(), "CREATE");
        return instance;
    }

    /** Writes the record. When the database refuses its values, says which ones: it only gives the name of a column. */
    private Object save(EntityMetadata meta, Object instance, Supplier<Object> write) {
        try {
            Object saved = write.get();
            entityManager.flush();
            return saved;
        } catch (RuntimeException failure) {
            ErrorCode why = ErrorMessages.refusal(failure);
            if (why == null || why == ErrorCode.REFERENCE_CONFLICT) throw failure;
            if (why == ErrorCode.DUPLICATE_VALUE) {
                String field = onlyUniqueField(meta, instance);
                if (field == null) throw failure;
                FlashApiException duplicate = new FlashApiException(why).on(field);
                duplicate.initCause(failure);
                throw duplicate;
            }
            FlashApiException refused = new FlashApiException(ErrorCode.VALIDATION_FAILED);
            for (FieldMetadata field : meta.fields()) {
                if (!field.isAcceptedInCreate() && !field.isAcceptedInUpdate()
                        || !EntityFields.isLoaded(instance, field.name())) continue;
                Object value = ReflectionUtils.getField(field.javaField(), instance);
                if (value == null && !field.nullable()) {
                    refused.refuse(field.name(), ErrorCode.VALUE_REQUIRED);
                } else if (value instanceof String text && text.length() > longest(field)) {
                    refused.refuse(field.name(), ErrorCode.VALUE_TOO_LONG, longest(field));
                }
            }
            for (ManyToOneDescriptor relation : meta.manyToOneDescriptors()) {
                Field field = relation.relationField();
                if (relation.required() && !field.getName().equals(meta.currentUserFieldName())
                        && EntityFields.isLoaded(instance, field.getName())
                        && ReflectionUtils.getField(field, instance) == null) {
                    refused.refuse(relation.fkFieldName(), ErrorCode.VALUE_REQUIRED);
                }
            }
            if (!refused.namesFields()) throw failure;
            refused.initCause(failure);
            throw refused;
        }
    }

    /** The field a duplicate can only come from, or null when there are several: databases only name the constraint. */
    private static String onlyUniqueField(EntityMetadata meta, Object instance) {
        Table table = meta.resolvedEntityClass().getAnnotation(Table.class);
        if (table != null && (table.uniqueConstraints().length > 0 || Arrays.stream(table.indexes()).anyMatch(Index::unique))) {
            return null;
        }
        for (ManyToOneDescriptor relation : meta.manyToOneDescriptors()) {
            JoinColumn column = relation.relationField().getAnnotation(JoinColumn.class);
            if (relation.relationField().isAnnotationPresent(OneToOne.class) || column != null && column.unique()) return null;
        }
        String found = null;
        for (FieldMetadata field : meta.fields()) {
            Column column = field.javaField().getAnnotation(Column.class);
            boolean unique = column != null && column.unique() || field.primaryKey() && !field.autoGenerated();
            if (!unique || !EntityFields.isLoaded(instance, field.name())
                    || ReflectionUtils.getField(field.javaField(), instance) == null) continue;
            if (found != null || field.hidden()) return null;
            found = field.name();
        }
        return found;
    }

    private static int longest(FieldMetadata field) {
        if (field.maxLength() != null) return field.maxLength();
        Column column = field.javaField().getAnnotation(Column.class);
        boolean free = field.javaField().isAnnotationPresent(Lob.class) || column != null && !column.columnDefinition().isEmpty();
        return free ? Integer.MAX_VALUE : 255; // the length of a column when nothing is said
    }

    /** The data of a new record, placed in the caller's tenant and data scope. */
    public Map<String, Object> confineCreate(EntityMetadata meta, Map<String, Object> data) {
        Map<String, Object> confined = new HashMap<>(data);
        tenantHandler.injectTenant(meta, confined);
        return confined;
    }

    /** The changes to a record, without any move to another tenant or data scope. */
    public Map<String, Object> confineUpdate(EntityMetadata meta, Map<String, Object> data) {
        Map<String, Object> confined = new HashMap<>(data);
        if (meta.isMultiTenant()) confined.remove(meta.tenantField());
        tenantHandler.checkScopeChange(meta, confined);
        return confined;
    }

    /** The application may set any attribute, but not move the record out of the caller's data. */
    private void adjust(EntityMetadata meta, Object instance, Consumer<Object> adjust) {
        boolean inside = tenantHandler.belongsToCurrentTenant(meta, instance);
        EntityFields.change(instance, () -> adjust.accept(instance));
        if (inside && !tenantHandler.belongsToCurrentTenant(meta, instance)) {
            throw new FlashApiException(ErrorCode.OUTSIDE_SCOPE, meta.entityName());
        }
    }

    @Transactional
    public Optional<Object> update(EntityMetadata meta, Object id, Map<String, Object> data) {
        return update(meta, id, data, instance -> { });
    }

    /** @param adjust what the application changes itself on the record, before it is saved */
    @Transactional
    public Optional<Object> update(EntityMetadata meta, Object id, Map<String, Object> data, Consumer<Object> adjust) {
        Object instance = meta.hasCustomLookupField()
                ? findByLookupField(meta, id).orElse(null)
                : entityManager.find(meta.resolvedEntityClass(), id);
        if (instance == null) return Optional.empty();
        if (!tenantHandler.belongsToCurrentTenant(meta, instance)) return Optional.empty();
        if (meta.softDelete() && softDeleteHandler.isDeleted(meta, instance)) return Optional.empty();

        // Snapshot before for audit diff
        Map<String, Object> beforeSnapshot = meta.auditTrackFields() ? snapshot(meta, instance) : null;

        Map<String, Object> mutableUpdateData = confineUpdate(meta, data);
        stripCurrentUserField(meta, mutableUpdateData);
        boolean counted = counterRegistry != null && counterRegistry.hasCountersFor(meta.entityClass());
        var countedTargets = counted ? counterRegistry.targetsOf(meta.entityClass(), instance) : null;
        applyFields(instance, meta.updatableFields(), mutableUpdateData, meta);
        adjust(meta, instance, adjust);
        fillAuditFields(instance, false);

        HttpServletRequest request = getCurrentRequest();
        runHooks(FlashBeforeUpdate.class, instance, request);

        Object merged = save(meta, instance, () -> entityManager.merge(instance));

        runHooks(FlashAfterUpdate.class, merged, request);
        if (counted) counterRegistry.onSourceUpdated(meta.entityClass(), merged, countedTargets);

        if (meta.auditTrackFields()) {
            auditService.logUpdate(meta, wrapSnapshot(meta, beforeSnapshot), merged);
        } else {
            auditService.logUpdate(meta, null, merged);
        }

        publish(meta, "UPDATE", merged);
        recordMetric(meta.entityName(), "UPDATE");
        return Optional.of(merged);
    }

    @Transactional
    public boolean delete(EntityMetadata meta, Object id) {
        Object instance = meta.hasCustomLookupField()
                ? findByLookupField(meta, id).orElse(null)
                : entityManager.find(meta.resolvedEntityClass(), id);
        if (instance == null) return false;
        if (!tenantHandler.belongsToCurrentTenant(meta, instance)) return false;
        if (meta.softDelete() && softDeleteHandler.isDeleted(meta, instance)) return false;

        HttpServletRequest request = getCurrentRequest();
        runHooks(FlashBeforeDelete.class, instance, request);
        loadBeforeDelete(meta, instance);

        if (meta.softDelete()) {
            Object realId = extractPrimaryKey(meta, instance);
            boolean deleted = softDeleteHandler.softDelete(meta, realId);
            if (deleted) {
                auditService.logDelete(meta, instance);
                runHooks(FlashAfterDelete.class, instance, request);
                updateCounters(meta, instance, false);
                publish(meta, "DELETE", instance);
                recordMetric(meta.entityName(), "DELETE");
            }
            return deleted;
        }

        auditService.logDelete(meta, instance);
        entityManager.remove(instance);
        entityManager.flush();

        runHooks(FlashAfterDelete.class, instance, request);

        updateCounters(meta, instance, false);
        publish(meta, "DELETE", instance);
        recordMetric(meta.entityName(), "DELETE");
        return true;
    }

    @Transactional
    public boolean restore(EntityMetadata meta, Object id) {
        if (!meta.softDelete()) return false;
        Object instance = findIncludingDeleted(meta, id).orElse(null);
        if (instance == null) return false;
        Object deletedAt = softDeleteHandler.deletedAt(meta, instance);
        boolean restored = softDeleteHandler.restore(meta, extractPrimaryKey(meta, instance));
        if (restored) {
            auditService.logRestore(meta, instance, softDeleteHandler.attributeName(), deletedAt);
            updateCounters(meta, instance, true);
            load(meta, instance);
            markAnnounced(meta, "RESTORE", instance);
            afterCommit(() -> broadcastEvent(meta, "RESTORE", instance));
        }
        return restored;
    }

    // --- Writes of an application service: FlashAPI adds the audit, the webhooks, the events and the metrics ---

    /** What the generated writes announced while an application service was running on this thread. */
    private final ThreadLocal<Set<String>> announced = new ThreadLocal<>();

    private void markAnnounced(EntityMetadata meta, String event, Object entity) {
        Set<String> events = announced.get();
        if (events != null) events.add(announcement(meta, event, entity));
    }

    private String announcement(EntityMetadata meta, String event, Object entity) {
        return event + " " + meta.entityName() + " " + extractPrimaryKey(meta, entity);
    }

    private <R> R collecting(Set<String> events, Supplier<R> write) {
        Set<String> outer = announced.get();
        announced.set(events);
        try {
            return write.get();
        } finally {
            if (outer == null) announced.remove();
            else announced.set(outer);
        }
    }

    @Transactional
    public Object create(EntityMetadata meta, FlashWriteOperations<Object, Object> service, Map<String, Object> data) {
        Set<String> events = new HashSet<>();
        Object created = collecting(events, () -> service.create(data));
        if (events.contains(announcement(meta, "CREATE", created))) return created;
        auditService.logCreate(meta, created);
        publish(meta, "CREATE", created);
        recordMetric(meta.entityName(), "CREATE");
        return created;
    }

    @Transactional
    public Optional<Object> update(EntityMetadata meta, FlashWriteOperations<Object, Object> service, Object id,
                                   Map<String, Object> data) {
        Map<String, Object> before = !meta.auditTrackFields() ? null
                : read(meta, service, id).map(entity -> snapshot(meta, entity)).orElseGet(Map::of);
        Set<String> events = new HashSet<>();
        Optional<Object> updated = collecting(events, () -> service.update(id, data));
        if (updated.isEmpty() || events.contains(announcement(meta, "UPDATE", updated.get()))) return updated;
        auditService.logUpdate(meta, before == null ? null : wrapSnapshot(meta, before), updated.get());
        publish(meta, "UPDATE", updated.get());
        recordMetric(meta.entityName(), "UPDATE");
        return updated;
    }

    @Transactional
    public boolean delete(EntityMetadata meta, FlashWriteOperations<Object, Object> service, Object id) {
        Object target = read(meta, service, id).orElse(null);
        if (target != null) loadBeforeDelete(meta, target);
        Set<String> events = new HashSet<>();
        boolean deleted = collecting(events, () -> service.delete(id));
        if (!deleted) return false;
        if (target == null) {
            log.warn("FlashAPI: {} deleted the {} {} that it cannot find: no audit entry, webhook or event for it",
                    service.getClass().getSimpleName(), meta.entityName(), id);
        } else if (!events.contains(announcement(meta, "DELETE", target))) {
            auditService.logDelete(meta, target);
            publish(meta, "DELETE", target);
            recordMetric(meta.entityName(), "DELETE");
        }
        return true;
    }

    @Transactional
    public boolean restore(EntityMetadata meta, FlashWriteOperations<Object, Object> service, Object id) {
        Object target = findIncludingDeleted(meta, id).orElse(null);
        Object deletedAt = target == null ? null : softDeleteHandler.deletedAt(meta, target);
        Set<String> events = new HashSet<>();
        boolean restored = collecting(events, () -> service.restore(id));
        if (!restored || target == null || events.contains(announcement(meta, "RESTORE", target))) return restored;
        auditService.logRestore(meta, target, softDeleteHandler.attributeName(), deletedAt);
        load(meta, target);
        afterCommit(() -> broadcastEvent(meta, "RESTORE", target));
        return true;
    }

    private Optional<Object> read(EntityMetadata meta, FlashWriteOperations<Object, Object> service, Object id) {
        return service instanceof FlashCrudOperations<Object, Object> reads ? reads.findById(id) : findById(meta, id);
    }

    public Object extractPrimaryKey(EntityMetadata meta, Object instance) {
        try {
            return EntityFields.read(meta.primaryKeyField().javaField(), instance);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read primary key from " + meta.entityName(), e);
        }
    }

    @Transactional(readOnly = true)
    public List<?> getHistory(EntityMetadata meta, Object id) {
        return auditService.getHistory(meta.entityName(), id.toString());
    }

    private List<Predicate> buildPredicates(CriteriaBuilder cb, Root<?> root,
                                            EntityMetadata meta, Map<String, String> filters,
                                            boolean showDeleted, String searchTerm) {
        List<Predicate> predicates = new ArrayList<>();

        // Multi-tenant filter
        Predicate tenantPred = tenantHandler.tenantPredicate(cb, root, meta);
        if (tenantPred != null) {
            predicates.add(tenantPred);
        }

        // Soft delete filter
        if (meta.softDelete()) {
            predicates.add(showDeleted
                    ? softDeleteHandler.onlyDeleted(cb, root)
                    : softDeleteHandler.notDeleted(cb, root));
        }

        // Full-text search across all String fields
        if (searchTerm != null && !searchTerm.isBlank()) {
            String pattern = "%" + literal(searchTerm) + "%";
            List<Predicate> searchPredicates = new ArrayList<>();
            for (FieldMetadata field : meta.fields()) {
                if (field.type() == String.class && field.isVisibleInResponse()) {
                    searchPredicates.add(cb.like(lowered(cb, root.get(field.name())), pattern, LIKE_ESCAPE));
                }
            }
            if (!searchPredicates.isEmpty()) {
                predicates.add(cb.or(searchPredicates.toArray(Predicate[]::new)));
            }
        }

        Map<String, FieldMetadata> fieldMap = meta.fieldsByName();
        Map<String, jakarta.persistence.criteria.Join<Object, Object>> joins = new java.util.HashMap<>();

        for (Map.Entry<String, String> entry : filters.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            ParsedFilter parsed = parseFilterKey(key);

            // Check for relation filter (e.g., category.id)
            if (parsed.fieldName.contains(".")) {
                String[] parts = parsed.fieldName.split("\\.", 2);
                if (parts.length == 2) {
                    String relationName = parts[0];
                    String targetField = parts[1];

                    // Reject deep nesting (max 1 level)
                    if (targetField.contains(".")) {
                        throw new FlashApiException(ErrorCode.UNSUPPORTED_FILTER, parsed.fieldName);
                    }

                    // Validate relation exists
                    io.github.hackermanme.flashapi.registry.RelationMetadata relation =
                            meta.relationsByName().get(relationName);
                    if (relation == null) continue; // silently ignore unknown relations

                    // Only allow @ManyToOne and @OneToOne
                    if (relation.type() == io.github.hackermanme.flashapi.registry.RelationMetadata.RelationType.ONE_TO_MANY ||
                        relation.type() == io.github.hackermanme.flashapi.registry.RelationMetadata.RelationType.MANY_TO_MANY) {
                        throw new FlashApiException(ErrorCode.UNSUPPORTED_FILTER, relationName);
                    }

                    // Reuse or create join
                    jakarta.persistence.criteria.Join<Object, Object> join = joins.get(relationName);
                    if (join == null) {
                        join = root.join(relationName);
                        joins.put(relationName, join);
                        EntityMetadata target = entities.get(relation.targetEntity());
                        if (target != null && target.isMultiTenant()) {
                            predicates.add(TenantContext.get() == null ? cb.disjunction()
                                    : cb.equal(join.get(target.tenantField()), TenantContext.get()));
                        }
                        Predicate scope = target == null ? null : tenantHandler.visiblePredicate(cb, join, target);
                        if (scope != null) predicates.add(scope);
                    }

                    // Build predicate on joined entity
                    Class<?> targetType = inferFieldType(relation.targetEntity(), targetField);
                    if (targetType != null) {
                        Predicate p = buildPredicate(cb, join.get(targetField), parsed, value, targetType);
                        if (p != null) predicates.add(p);
                    }
                    continue;
                }
            }

            // Standard field filter
            FieldMetadata field = fieldMap.get(parsed.fieldName);
            if (field == null || !field.isVisibleInResponse()) continue;

            Predicate p = buildPredicate(cb, root.get(parsed.fieldName), parsed, value, field.type());
            if (p != null) predicates.add(p);
        }

        return predicates;
    }

    private Predicate buildPredicate(CriteriaBuilder cb, Path<?> path,
                                     ParsedFilter filter, String value, Class<?> type) {
        if (TEXT_OPERATORS.contains(filter.operator) && type != String.class) {
            throw new FlashApiException(ErrorCode.UNSUPPORTED_FILTER, filter.fieldName + "." + filter.operator);
        }
        try {
            return buildPredicate(cb, path, filter.operator, value, type);
        } catch (FlashApiException e) {
            throw e.on(filter.fieldName);
        }
    }

    @SuppressWarnings("unchecked")
    private Predicate buildPredicate(CriteriaBuilder cb, Path<?> path,
                                     String op, String value, Class<?> type) {
        return switch (op) {
            case "eq" -> cb.equal(path, ValueConverter.convert(value, type));
            case "neq" -> cb.notEqual(path, ValueConverter.convert(value, type));
            case "gt" -> cb.greaterThan((Path<Comparable>) path, (Comparable) ValueConverter.convert(value, type));
            case "gte" -> cb.greaterThanOrEqualTo((Path<Comparable>) path, (Comparable) ValueConverter.convert(value, type));
            case "lt" -> cb.lessThan((Path<Comparable>) path, (Comparable) ValueConverter.convert(value, type));
            case "lte" -> cb.lessThanOrEqualTo((Path<Comparable>) path, (Comparable) ValueConverter.convert(value, type));
            case "contains" -> cb.like(lowered(cb, (Path<String>) path), "%" + literal(value) + "%", LIKE_ESCAPE);
            case "startswith" -> cb.like(lowered(cb, (Path<String>) path), literal(value) + "%", LIKE_ESCAPE);
            case "endswith" -> cb.like(lowered(cb, (Path<String>) path), "%" + literal(value), LIKE_ESCAPE);
            case "isnull" -> "true".equalsIgnoreCase(value) ? cb.isNull(path) : cb.isNotNull(path);
            case "in" -> {
                String[] parts = value.split(",");
                List<Object> values = Arrays.stream(parts).map(v -> ValueConverter.convert(v.trim(), type)).toList();
                yield path.in(values);
            }
            default -> null;
        };
    }

    /** Hibernate refuses lower() on a long text (@Lob), which databases accept. */
    private static Expression<String> lowered(CriteriaBuilder cb, Path<String> path) {
        return path.getModel() instanceof SingularAttribute<?, ?> attribute
                && attribute.getJavaMember() instanceof AnnotatedElement member && member.isAnnotationPresent(Lob.class)
                && cb instanceof HibernateCriteriaBuilder hibernate
                ? hibernate.sql("lower(?)", String.class, path) : cb.lower(path);
    }

    // not a backslash: MySQL and PostgreSQL do not read it the same way in a string
    private static final char LIKE_ESCAPE = '!';

    /** The text as typed: its "%" and "_" are characters to find, not wildcards. */
    private static String literal(String text) {
        return text.toLowerCase().replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /** A misspelled filter would answer with everything: the client must know. */
    public void requireKnownFilters(EntityMetadata meta, Set<String> keys) {
        for (String key : keys) {
            if (!"deleted".equals(key) && !"search".equals(key) && !isKnownFilter(meta, parseFilterKey(key).fieldName)) {
                throw new FlashApiException(ErrorCode.UNKNOWN_FILTER, String.join(", ", filterNames(meta))).on(key);
            }
        }
    }

    private boolean isKnownFilter(EntityMetadata meta, String name) {
        int dot = name.indexOf('.');
        if (dot < 0) {
            FieldMetadata field = meta.fieldsByName().get(name);
            return field != null && field.isVisibleInResponse();
        }
        RelationMetadata relation = meta.relationsByName().get(name.substring(0, dot));
        String target = name.substring(dot + 1);
        // past one level, the query says why it refuses
        return relation != null && (target.contains(".") || inferFieldType(relation.targetEntity(), target) != null);
    }

    /** What a list can be filtered by, besides the attributes of its relations. */
    public static SortedSet<String> filterNames(EntityMetadata meta) {
        SortedSet<String> names = new TreeSet<>();
        meta.visibleFields().forEach(field -> names.add(field.name()));
        meta.manyToOneDescriptors().forEach(to -> names.add(to.relationField().getName() + ".id"));
        return names;
    }

    private ParsedFilter parseFilterKey(String key) {
        int dot = key.lastIndexOf('.');
        if (dot > 0 && dot < key.length() - 1) {
            String possibleOp = key.substring(dot + 1);
            if (OPERATORS.contains(possibleOp)) {
                return new ParsedFilter(key.substring(0, dot), possibleOp);
            }
        }
        return new ParsedFilter(key, "eq");
    }

    private static final Set<String> OPERATORS = Set.of(
            "eq", "neq", "gt", "gte", "lt", "lte",
            "contains", "startswith", "endswith", "isnull", "in");

    public static SortedSet<String> filterOperators() {
        return new TreeSet<>(OPERATORS);
    }

    private static final Set<String> TEXT_OPERATORS = Set.of("contains", "startswith", "endswith");

    private Object instantiate(EntityMetadata meta) {
        try {
            return meta.resolvedEntityClass().getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            throw new IllegalStateException(
                    meta.entityName() + " must have a public no-arg constructor", e);
        }
    }

    private void applyFields(Object instance, List<FieldMetadata> fields, Map<String, Object> data, EntityMetadata metadata) {
        for (FieldMetadata field : fields) {
            if (!data.containsKey(field.name())) continue;
            Object value = data.get(field.name());
            try {
                Object finalValue = coerce(value, field.type(), field.name());
                if (field.password() && finalValue instanceof String raw) {
                    finalValue = hashPassword(raw);
                }
                EntityFields.write(field.javaField(), instance, finalValue);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Cannot set " + field.name() + " on " + instance.getClass().getSimpleName(), e);
            }
        }

        // Resolve @ManyToOne relations via FK IDs (e.g., "categoryId": 1 -> Category entity)
        for (io.github.hackermanme.flashapi.registry.ManyToOneDescriptor descriptor : metadata.manyToOneDescriptors()) {
            String fkFieldName = descriptor.fkFieldName();
            if (!data.containsKey(fkFieldName)) continue;
            Object idValue = data.get(fkFieldName);
            if (idValue == null) {
                // Set null on the relation field
                try {
                    EntityFields.write(descriptor.relationField(), instance, null);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("Cannot set null on " + descriptor.relationField().getName(), e);
                }
            } else {
                // Resolve FK ID to managed entity reference
                Object convertedId = coerce(idValue, descriptor.targetIdType(), fkFieldName);
                requireSameTenant(descriptor.targetEntity(), convertedId);
                Object reference = reference(descriptor.targetEntity(), convertedId);
                try {
                    EntityFields.write(descriptor.relationField(), instance, reference);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("Cannot set relation " + descriptor.relationField().getName(), e);
                }
            }
        }
    }

    private Object reference(Class<?> target, Object id) {
        Class<?> type = EntityMetadata.resolveClass(target);
        if (!NativeDetector.inNativeImage()) return entityManager.getReference(type, id);
        // Hibernate cannot create the proxy of a reference there: the record is read instead
        Object found = entityManager.find(type, id);
        if (found == null) throw new FlashApiException(ErrorCode.REFERENCE_CONFLICT);
        return found;
    }

    /** Id of the related record, without loading it. */
    public Object relatedId(ManyToOneDescriptor relation, Object instance) {
        try {
            Object related = EntityFields.read(relation.relationField(), instance);
            return related == null ? null
                    : entityManager.getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(related);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read " + relation.relationField().getName(), e);
        }
    }

    private void requireSameTenant(Class<?> targetClass, Object id) {
        EntityMetadata target = entities.get(targetClass);
        if (target == null || !target.isPartitioned()) return;
        // outside an HTTP request (jobs, scripts) there is no tenant to enforce
        if (TenantContext.get() == null && getCurrentRequest() == null) return;
        Object entity = entityManager.find(target.resolvedEntityClass(), id);
        if (target.isMultiTenant() && TenantContext.get() == null || entity == null
                || !tenantHandler.belongsToCurrentTenant(target, entity)) {
            throw new FlashApiException(ErrorCode.UNKNOWN_REFERENCE, target.entityName(), id);
        }
    }

    private void requireSortable(EntityMetadata meta, String property) {
        boolean visible = meta.visibleFields().stream().anyMatch(f -> f.name().equals(property))
                || meta.relationsByName().containsKey(property);
        if (!visible) {
            throw new FlashApiException(ErrorCode.UNSUPPORTED_SORT, property);
        }
    }

    private Object coerce(Object value, Class<?> target, String field) {
        if (value == null) return null;
        if (target.isInstance(value)) return value;
        try {
            return ValueConverter.convert(value.toString(), target);
        } catch (FlashApiException e) {
            throw e.on(field);
        }
    }

    private Map<String, Object> snapshot(EntityMetadata meta, Object entity) {
        return EntityFields.values(meta.visibleFields(), entity);
    }

    private Map<String, Object> serialize(EntityMetadata meta, Object entity) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (FieldMetadata field : meta.visibleFields()) {
            try {
                if (field.type().isAnnotationPresent(jakarta.persistence.Entity.class)) continue;
                Object value = EntityFields.read(field.javaField(), entity);
                map.put(field.name(), toJsonSafe(value));
            } catch (IllegalAccessException e) {
                map.put(field.name(), null);
            }
        }
        return map;
    }

    private Object toJsonSafe(Object value) {
        if (value == null) return null;
        if (value instanceof Number || value instanceof Boolean || value instanceof String) return value;
        if (value instanceof Enum<?> e) return e.name();
        if (value instanceof java.time.temporal.Temporal) return value.toString();
        if (value instanceof java.util.UUID) return value.toString();
        return value.toString();
    }

    /**
     * Wraps a snapshot map into a proxy-like object for audit diffing.
     * AuditService.diffFields reads fields via reflection, so we need the real entity or a wrapper.
     */
    private Object wrapSnapshot(EntityMetadata meta, Map<String, Object> snapshot) {
        Object proxy = instantiate(meta);
        for (FieldMetadata f : meta.visibleFields()) {
            if (snapshot.containsKey(f.name())) {
                try {
                    EntityFields.write(f.javaField(), proxy, snapshot.get(f.name()));
                } catch (IllegalAccessException ignored) {}
            }
        }
        return proxy;
    }

    private record ParsedFilter(String fieldName, String operator) {}

    /**
     * Infers the field type of a target entity for relation filters.
     * Uses reflection to find the field on the target entity class.
     */
    private Class<?> inferFieldType(Class<?> targetEntity, String fieldName) {
        try {
            java.lang.reflect.Field field = targetEntity.getDeclaredField(fieldName);
            if (field.isAnnotationPresent(io.github.hackermanme.flashapi.annotation.FlashHidden.class)
                    || field.isAnnotationPresent(io.github.hackermanme.flashapi.annotation.FlashWriteOnly.class)) {
                return null;
            }
            return field.getType();
        } catch (NoSuchFieldException e) {
            // Try parent class
            Class<?> parent = targetEntity.getSuperclass();
            if (parent != null && parent != Object.class) {
                return inferFieldType(parent, fieldName);
            }
            return null;
        }
    }

    private String hashPassword(String raw) {
        if (!CurrentAuthentication.isSecurityPresent()) {
            throw new IllegalStateException(
                    "FlashAPI: @FlashWriteOnly(password=true) requires spring-boot-starter-security on the classpath");
        }
        return CurrentAuthentication.bcrypt(raw);
    }

    private void updateCounters(EntityMetadata meta, Object instance, boolean created) {
        var registry = this.counterRegistry;
        if (registry == null || !registry.hasCountersFor(meta.entityClass())) return;
        if (created) {
            registry.onSourceCreated(meta.entityClass(), instance);
        } else {
            registry.onSourceDeleted(meta.entityClass(), instance);
        }
    }

    private void stripCurrentUserField(EntityMetadata meta, Map<String, Object> data) {
        if (!meta.hasCurrentUserField()) return;
        data.remove(meta.currentUserFieldName());
        if (meta.currentUserFieldIsRelation()) {
            data.remove(meta.currentUserFieldName() + "Id");
        }
    }

    private void injectCurrentUser(EntityMetadata meta, Object instance) {
        if (!meta.hasCurrentUserField()) return;

        Object resolvedId = resolveCurrentUserIdentifier();
        if (resolvedId == null) {
            log.warn("FlashAPI: could not resolve current user for field '{}' on entity '{}'. " +
                    "The field will be null. If using a FlashPrincipalResolver, verify it returns a non-null value.",
                    meta.currentUserFieldName(), meta.entityName());
            return;
        }

        try {
            if (meta.currentUserFieldIsRelation()) {
                Object convertedId = convertToTargetType(resolvedId, meta.currentUserTargetIdType());
                Object reference = reference(meta.currentUserTargetEntity(), convertedId);
                EntityFields.write(meta.currentUserJavaField(), instance, reference);
            } else {
                Class<?> fieldType = meta.currentUserJavaField().getType();
                Object convertedValue = convertToTargetType(resolvedId, fieldType);
                EntityFields.write(meta.currentUserJavaField(), instance, convertedValue);
            }
        } catch (Exception e) {
            throw new IllegalStateException(
                    "FlashAPI: failed to inject current user (resolved='" + resolvedId + "', type=" +
                    resolvedId.getClass().getSimpleName() + ") into field '" + meta.currentUserFieldName() +
                    "' on entity '" + meta.entityName() + "'. " +
                    "Check that the resolved value matches the target field type (" +
                    (meta.currentUserFieldIsRelation() ? meta.currentUserTargetIdType().getSimpleName() : meta.currentUserJavaField().getType().getSimpleName()) +
                    ").", e);
        }
    }

    private Object resolveCurrentUserIdentifier() {
        var authentication = CurrentAuthentication.get();
        if (authentication == null) return null;
        try {
            if (principalResolver != null) return principalResolver.resolve(authentication);

            Object principal = authentication.getPrincipal();
            if (principal == null) return null;
            Field idField = findPrincipalIdField(principal.getClass());
            return idField != null ? getIdViaGetter(principal, idField) : authentication.getName();
        } catch (Exception e) {
            log.warn("FlashAPI: failed to resolve current user identity: {}", e.getMessage(), e);
            return null;
        }
    }

    private static Object getIdViaGetter(Object entity, Field idField) throws Exception {
        String fieldName = idField.getName();
        String getterName = "get" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
        try {
            java.lang.reflect.Method getter = entity.getClass().getMethod(getterName);
            return getter.invoke(entity);
        } catch (NoSuchMethodException e) {
            idField.setAccessible(true);
            return EntityFields.read(idField, entity);
        } catch (java.lang.reflect.InvocationTargetException e) {
            idField.setAccessible(true);
            return EntityFields.read(idField, entity);
        }
    }

    private static Field findPrincipalIdField(Class<?> clazz) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Field f : current.getDeclaredFields()) {
                if (f.isAnnotationPresent(jakarta.persistence.Id.class)) {
                    return f;
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private Object convertToTargetType(Object value, Class<?> targetType) {
        if (value == null) return null;
        if (targetType.isInstance(value)) return value;
        String str = value.toString();
        if (targetType == String.class) return str;
        if (targetType == Long.class || targetType == long.class) return Long.parseLong(str);
        if (targetType == Integer.class || targetType == int.class) return Integer.parseInt(str);
        if (targetType == java.util.UUID.class) return java.util.UUID.fromString(str);
        return value;
    }

    private void fillAuditFields(Object instance, boolean isCreate) {
        String currentUser = CurrentAuthentication.name();
        if (currentUser == null) return;

        Class<?> clazz = instance.getClass();
        while (clazz != null && clazz != Object.class) {
            for (Field field : clazz.getDeclaredFields()) {
                boolean isCreatedBy = isCreate && field.isAnnotationPresent(CreatedBy.class);
                boolean isModifiedBy = field.isAnnotationPresent(LastModifiedBy.class);
                if (isCreatedBy || isModifiedBy) {
                    field.setAccessible(true);
                    try {
                        if (field.getType() == String.class) {
                            EntityFields.write(field, instance, currentUser);
                        }
                    } catch (IllegalAccessException ignored) {}
                }
            }
            clazz = clazz.getSuperclass();
        }
    }
}
