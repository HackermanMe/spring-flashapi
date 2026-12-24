package io.github.hackermanme.flashapi.registry;

import jakarta.persistence.Transient;
import org.hibernate.Hibernate;
import org.hibernate.bytecode.enhance.spi.interceptor.BytecodeLazyAttributeInterceptor;
import org.hibernate.bytecode.enhance.spi.interceptor.LazyAttributeLoadingInterceptor;
import org.hibernate.engine.spi.PersistentAttributeInterceptable;
import org.hibernate.engine.spi.SelfDirtinessTracker;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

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

    /**
     * Runs code of the application that may change the entity. Hibernate only sees the changes made inside
     * an enhanced class: a hook that assigns a field directly would otherwise change nothing in the database.
     */
    public static void change(Object entity, Runnable code) {
        if (!(entity instanceof SelfDirtinessTracker tracker)) {
            code.run();
            return;
        }
        Map<Field, Object> before = new LinkedHashMap<>();
        Set<Field> unloaded = new HashSet<>();
        ReflectionUtils.doWithFields(entity.getClass(), field -> {
            field.setAccessible(true);
            before.put(field, field.get(entity));
            if (!isLoaded(entity, field.getName())) unloaded.add(field);
        }, EntityFields::isAttribute);

        code.run();

        before.forEach((field, value) -> {
            if (ReflectionUtils.getField(field, entity) == value) return;
            // reading a lazy attribute fills its field too, and that is not a change
            if (unloaded.contains(field) && isLoaded(entity, field.getName())) return;
            tracker.$$_hibernate_trackChange(field.getName());
            if (interceptor(entity) instanceof LazyAttributeLoadingInterceptor lazy) {
                lazy.attributeInitialized(field.getName());
            }
        });
    }

    private static boolean isAttribute(Field field) {
        return !Modifier.isStatic(field.getModifiers()) && !Modifier.isTransient(field.getModifiers())
                && !field.isAnnotationPresent(Transient.class) && !field.getName().startsWith("$$_hibernate");
    }

    /** Whether the attribute has its value, or is still to be read from the database. */
    public static boolean isLoaded(Object entity, String name) {
        return !(interceptor(entity) instanceof BytecodeLazyAttributeInterceptor lazy) || lazy.isAttributeLoaded(name);
    }

    private static Object interceptor(Object entity) {
        return entity instanceof PersistentAttributeInterceptable enhanced ? enhanced.$$_hibernate_getInterceptor() : null;
    }
}
