package io.github.hackermanme.flashapi.registry;

import org.hibernate.Hibernate;
import org.hibernate.bytecode.enhance.spi.interceptor.BytecodeLazyAttributeInterceptor;
import org.hibernate.bytecode.enhance.spi.interceptor.LazyAttributeLoadingInterceptor;
import org.hibernate.engine.spi.PersistentAttributeInterceptable;
import org.hibernate.engine.spi.SelfDirtinessTracker;

import java.lang.reflect.Field;

/**
 * Reads and writes the fields of an entity. Reflection alone is not enough with a lazy proxy, nor with
 * an entity enhanced by Hibernate at build time: what is not loaded yet would be read as {@code null},
 * and a change would never reach the database.
 */
public final class EntityFields {

    private EntityFields() {}

    public static Object read(Field field, Object entity) throws IllegalAccessException {
        Object real = Hibernate.unproxy(entity);
        if (!isLoaded(real, field.getName())) {
            Hibernate.initialize(real);
            if (interceptor(real) instanceof LazyAttributeLoadingInterceptor lazy
                    && !lazy.isAttributeLoaded(field.getName())) {
                return lazy.fetchAttribute(real, field.getName());
            }
        }
        return field.get(real);
    }

    public static void write(Field field, Object entity, Object value) throws IllegalAccessException {
        field.set(entity, value);
        if (entity instanceof SelfDirtinessTracker tracker) {
            tracker.$$_hibernate_trackChange(field.getName());
        }
        if (interceptor(entity) instanceof LazyAttributeLoadingInterceptor lazy) {
            lazy.attributeInitialized(field.getName());
        }
    }

    private static boolean isLoaded(Object entity, String name) {
        return !(interceptor(entity) instanceof BytecodeLazyAttributeInterceptor lazy) || lazy.isAttributeLoaded(name);
    }

    private static Object interceptor(Object entity) {
        return entity instanceof PersistentAttributeInterceptable enhanced ? enhanced.$$_hibernate_getInterceptor() : null;
    }
}
