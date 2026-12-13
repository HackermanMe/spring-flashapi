package io.github.hackermanme.flashapi.aot;

import io.github.hackermanme.flashapi.registry.EntityScanner;
import jakarta.persistence.Entity;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.ResolvableType;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Looks for the entities when the application is built: a native executable has no classpath to scan.
 * Their names are kept in a file, and their members are declared for reflection.
 */
final class FlashAotProcessor implements BeanFactoryInitializationAotProcessor {

    @Override
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beans) {
        String[] packages = EntityScanner.basePackages(beans);
        if (packages.length == 0) return null;
        List<Class<?>> entities = EntityScanner.findEntities(packages);
        return (generation, code) -> {
            generation.getGeneratedFiles().addResourceFile(EntityScanner.ENTITIES_FILE,
                    entities.stream().map(Class::getName).collect(Collectors.joining("\n")));
            RuntimeHints hints = generation.getRuntimeHints();
            hints.resources().registerPattern(EntityScanner.ENTITIES_FILE);
            Set<Class<?>> seen = new HashSet<>();
            for (Class<?> entity : entities) register(entity, hints, seen);
        };
    }

    /** With its parents, and the entities it refers to: their identifiers are read too. */
    private static void register(Class<?> type, RuntimeHints hints, Set<Class<?>> seen) {
        if (type == null || type == Object.class || !seen.add(type)) return;
        hints.reflection().registerType(type,
                MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_PUBLIC_METHODS);
        for (Field field : type.getDeclaredFields()) {
            hints.reflection().registerField(field);
            ResolvableType fieldType = ResolvableType.forField(field);
            registerEntity(fieldType.resolve(), hints, seen);
            for (Class<?> argument : fieldType.resolveGenerics(Object.class)) registerEntity(argument, hints, seen);
        }
        register(type.getSuperclass(), hints, seen);
    }

    private static void registerEntity(Class<?> type, RuntimeHints hints, Set<Class<?>> seen) {
        if (type != null && type.isAnnotationPresent(Entity.class)) register(type, hints, seen);
    }
}
