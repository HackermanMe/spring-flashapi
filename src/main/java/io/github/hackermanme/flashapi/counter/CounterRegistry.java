package io.github.hackermanme.flashapi.counter;

import io.github.hackermanme.flashapi.registry.EntityFields;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * Global registry of counter relationships. Built once after entity scanning.
 * Maps source entity classes to the counters they drive.
 *
 * On CREATE of a source entity: increments all associated counters.
 * On DELETE of a source entity: decrements all associated counters.
 * Uses atomic JPQL UPDATE (no read-modify-write race condition).
 */
public final class CounterRegistry {

    private static final Logger log = LoggerFactory.getLogger(CounterRegistry.class);

    private final Map<Class<?>, List<CounterDescriptor>> bySource;
    private final EntityManager entityManager;

    public CounterRegistry(List<CounterDescriptor> descriptors, EntityManager entityManager) {
        this.entityManager = entityManager;
        Map<Class<?>, List<CounterDescriptor>> map = new HashMap<>();
        for (CounterDescriptor d : descriptors) {
            map.computeIfAbsent(d.sourceEntity(), k -> new ArrayList<>()).add(d);
        }
        this.bySource = Collections.unmodifiableMap(map);
        if (!descriptors.isEmpty()) {
            log.info("FlashAPI: {} counter(s) registered", descriptors.size());
        }
    }

    public void onSourceCreated(Class<?> sourceEntity, Object sourceInstance) {
        updateCounters(sourceEntity, sourceInstance, 1);
    }

    public void onSourceDeleted(Class<?> sourceEntity, Object sourceInstance) {
        updateCounters(sourceEntity, sourceInstance, -1);
    }

    public boolean hasCountersFor(Class<?> sourceEntity) {
        return bySource.containsKey(sourceEntity);
    }

    /** The records currently counting this source, to compare after it has been changed. */
    public Map<CounterDescriptor, Object> targetsOf(Class<?> sourceEntity, Object sourceInstance) {
        Map<CounterDescriptor, Object> targets = new HashMap<>();
        for (CounterDescriptor counter : bySource.getOrDefault(sourceEntity, List.of())) {
            targets.put(counter, targetId(counter, sourceInstance));
        }
        return targets;
    }

    /** Moves the count when an update has pointed the source at another record. */
    public void onSourceUpdated(Class<?> sourceEntity, Object sourceInstance, Map<CounterDescriptor, Object> before) {
        targetsOf(sourceEntity, sourceInstance).forEach((counter, after) -> {
            Object previous = before.get(counter);
            if (Objects.equals(previous, after)) return;
            add(counter, previous, -1);
            add(counter, after, 1);
        });
    }

    private void updateCounters(Class<?> sourceEntity, Object sourceInstance, int delta) {
        for (CounterDescriptor counter : bySource.getOrDefault(sourceEntity, List.of())) {
            add(counter, targetId(counter, sourceInstance), delta);
        }
    }

    private Object targetId(CounterDescriptor counter, Object sourceInstance) {
        try {
            Object related = EntityFields.read(counter.relationJavaField(), sourceInstance);
            return related == null ? null : extractId(related);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read relation " + counter.relationJavaField().getName(), e);
        }
    }

    private void add(CounterDescriptor counter, Object targetId, int delta) {
        if (targetId == null) return;
        var type = entityManager.getMetamodel().entity(counter.targetEntity());
        String idName = type.getId(type.getIdType().getJavaType()).getName();
        String jpql = "UPDATE " + type.getName()
                + " e SET e." + counter.counterFieldName()
                + " = e." + counter.counterFieldName() + " + :delta"
                + " WHERE e." + idName + " = :id";

        int updated = entityManager.createQuery(jpql)
                .setParameter("delta", delta)
                .setParameter("id", targetId)
                .executeUpdate();

        if (updated > 0) {
            // refresh so that a stale copy in the persistence context does not overwrite the update
            Object managed = entityManager.find(counter.targetEntity(), targetId);
            if (managed != null) {
                entityManager.refresh(managed);
            }
        }
    }

    private Object extractId(Object entity) {
        return entityManager.getEntityManagerFactory()
                .getPersistenceUnitUtil().getIdentifier(entity);
    }
}
