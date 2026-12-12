package io.github.hackermanme.flashapi.service;

import io.github.hackermanme.flashapi.annotation.FlashService;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;

import java.util.HashMap;
import java.util.Map;

/**
 * Resolves the CRUD service for a given entity. Checks two sources in order:
 * 1. Any bean annotated with @FlashService(Entity.class)
 * 2. A bean named {entityName}Service implementing FlashCrudOperations
 *
 * Falls back to GenericCrudService if no custom service is found.
 */
public final class ServiceResolver {

    private static final Logger log = LoggerFactory.getLogger(ServiceResolver.class);

    private final ApplicationContext context;
    private final Map<Class<?>, FlashWriteOperations<?, ?>> resolved = new HashMap<>();

    public ServiceResolver(ApplicationContext context) {
        this.context = context;
    }

    public FlashWriteOperations<Object, Object> resolve(EntityMetadata meta) {
        return resolve(meta.entityClass());
    }

    @SuppressWarnings("unchecked")
    public FlashWriteOperations<Object, Object> resolve(Class<?> entityClass) {
        FlashWriteOperations<?, ?> cached = resolved.get(entityClass);
        if (cached != null) {
            return (FlashWriteOperations<Object, Object>) cached;
        }

        FlashWriteOperations<?, ?> service = findByAnnotation(entityClass);
        if (service == null) {
            service = findByConvention(entityClass.getSimpleName());
        }

        if (service != null) {
            resolved.put(entityClass, service);
            log.info("FlashAPI: custom service found for {} → {}", entityClass.getSimpleName(),
                    service.getClass().getSimpleName());
            return (FlashWriteOperations<Object, Object>) service;
        }

        return null;
    }

    private FlashWriteOperations<?, ?> findByAnnotation(Class<?> entityClass) {
        Map<String, Object> beans = context.getBeansWithAnnotation(FlashService.class);
        for (Object bean : beans.values()) {
            FlashService ann = bean.getClass().getAnnotation(FlashService.class);
            if (ann == null) {
                Class<?> superclass = bean.getClass().getSuperclass();
                if (superclass != null) {
                    ann = superclass.getAnnotation(FlashService.class);
                }
            }
            if (ann != null && ann.value().getName().equals(entityClass.getName()) && bean instanceof FlashWriteOperations<?, ?> ops) {
                return ops;
            }
        }
        return null;
    }

    private FlashWriteOperations<?, ?> findByConvention(String entityName) {
        String beanName = Character.toLowerCase(entityName.charAt(0)) + entityName.substring(1) + "Service";
        if (context.containsBean(beanName)) {
            Object bean = context.getBean(beanName);
            if (bean instanceof FlashWriteOperations<?, ?> ops) {
                return ops;
            }
        }
        return null;
    }
}
