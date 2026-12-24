package io.github.hackermanme.flashapi.registry;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import org.springframework.util.ClassUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.aot.AotDetector;
import java.nio.charset.StandardCharsets;
import java.io.UncheckedIOException;
import java.io.InputStream;
import java.io.IOException;
import io.github.hackermanme.flashapi.autoconfigure.FlashProperties;
import io.github.hackermanme.flashapi.annotation.FlashCounter;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashExportExclude;
import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashReadOnly;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.annotation.FlashWriteOnly;
import io.github.hackermanme.flashapi.counter.CounterDescriptor;
import jakarta.persistence.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Scans classpath for @FlashEntity classes and builds immutable EntityMetadata.
 * Runs once at startup. All reflection (setAccessible) happens here, never at request time.
 */
public final class EntityScanner {

    private static final Logger log = LoggerFactory.getLogger(EntityScanner.class);

    /** Written when the application is built for a native executable. */
    public static final String ENTITIES_FILE = "META-INF/flashapi/entities";

    private EntityScanner() {}

    /**
     * @param features   global switches, applied on top of each entity's own
     * @param hasService whether the application handles the writes of this entity itself
     */
    public static List<EntityMetadata> scan(String[] basePackages, FlashProperties features,
                                            Predicate<Class<?>> hasService) {
        List<EntityMetadata> results = new ArrayList<>();
        for (Class<?> clazz : AotDetector.useGeneratedArtifacts() ? readEntities() : findEntities(basePackages)) {
            EntityMetadata metadata = buildMetadata(clazz, features, hasService);
            results.add(metadata);
            log.info("FlashAPI: registered {} → /{}", clazz.getSimpleName(), metadata.path());
        }
        return Collections.unmodifiableList(results);
    }

    /** The packages of @EnableFlashApi, or the one of the class that carries it. */
    public static String[] basePackages(ListableBeanFactory beans) {
        for (String name : beans.getBeanNamesForAnnotation(EnableFlashApi.class)) {
            Class<?> type = beans.getType(name, false);
            if (type == null) continue;
            type = ClassUtils.getUserClass(type);
            EnableFlashApi annotation = type.getAnnotation(EnableFlashApi.class);
            if (annotation != null) {
                return annotation.basePackages().length > 0
                        ? annotation.basePackages() : new String[]{type.getPackageName()};
            }
        }
        return new String[0];
    }

    public static List<Class<?>> findEntities(String... basePackages) {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(FlashEntity.class));
        List<Class<?>> entities = new ArrayList<>();
        for (String basePackage : basePackages) {
            for (BeanDefinition candidate : scanner.findCandidateComponents(basePackage)) {
                refuseRemovedAnnotations(candidate);
                entities.add(load(candidate.getBeanClassName()));
            }
        }
        return entities;
    }

    private static final String ANNOTATIONS = "io.github.hackermanme.flashapi.annotation.";
    private static final Map<String, String> REMOVED = Map.of(
            "FlashAudit", "@FlashEntity(audit, trackFields)",
            "FlashMultiTenant", "@FlashEntity(tenantField)",
            "FlashWebhook", "@FlashEntity(webhook, webhookEvents)",
            "FeatureGuard", "@FlashEntity(maxRecords)");

    /** The JVM ignores an annotation it cannot load: an old tenant rule would silently stop applying. */
    private static void refuseRemovedAnnotations(BeanDefinition candidate) {
        if (!(candidate instanceof AnnotatedBeanDefinition annotated)) return;
        REMOVED.forEach((name, replacement) -> {
            if (annotated.getMetadata().hasAnnotation(ANNOTATIONS + name)) {
                throw new IllegalStateException("FlashAPI: " + candidate.getBeanClassName() + " uses @" + name
                        + ", which no longer exists. Use " + replacement + " instead");
            }
        });
    }

    /** What findEntities found when the application was built. */
    private static List<Class<?>> readEntities() {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        try (InputStream file = classLoader.getResourceAsStream(ENTITIES_FILE)) {
            if (file == null) {
                throw new IllegalStateException("FlashAPI: " + ENTITIES_FILE + " is missing. Build the application "
                        + "again with the process-aot goal of Spring Boot.");
            }
            List<Class<?>> entities = new ArrayList<>();
            new String(file.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank())
                    .forEach(name -> entities.add(load(name)));
            return entities;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Class<?> load(String name) {
        return ClassUtils.resolveClassName(name, Thread.currentThread().getContextClassLoader());
    }

    private static EntityMetadata buildMetadata(Class<?> clazz, FlashProperties features, Predicate<Class<?>> hasService) {
        FlashEntity annotation = clazz.getAnnotation(FlashEntity.class);

        String path = annotation.path().isEmpty() ? pluralize(clazz.getSimpleName()) : annotation.path();
        Set<CrudOperation> ops = resolveOperations(annotation);
        if (features.isEndpointsOnly() && !hasService.test(clazz)) {
            ops = ops.stream().filter(op -> op == CrudOperation.LIST || op == CrudOperation.READ)
                    .collect(Collectors.toUnmodifiableSet());
        }

        boolean auditEnabled = features.getAudit().isEnabled() && annotation.audit();
        boolean auditTrackFields = annotation.trackFields();
        String tenantField = annotation.tenantField().isEmpty() ? null : annotation.tenantField();
        boolean webhookEnabled = features.getWebhook().isEnabled() && annotation.webhook();
        String[] webhookEvents = annotation.webhook() ? annotation.webhookEvents()
                : new String[]{"CREATE", "UPDATE", "DELETE"};
        long maxRecords = Math.max(annotation.maxRecords(), 0);

        List<FieldMetadata> fields = new ArrayList<>();
        List<RelationMetadata> relations = new ArrayList<>();
        FieldMetadata pkField = null;

        for (Field field : collectInstanceFields(clazz)) {
            field.setAccessible(true);
            RelationMetadata rel = buildRelationMetadata(field);
            if (rel != null) {
                relations.add(rel);
            } else {
                FieldMetadata fm = buildFieldMetadata(field);
                fields.add(fm);
                if (fm.primaryKey()) {
                    pkField = fm;
                }
            }
        }

        if (pkField == null) {
            throw new IllegalStateException(
                    "@FlashEntity " + clazz.getName() + " must have a field annotated with @Id");
        }

        List<FieldMetadata> immutableFields = Collections.unmodifiableList(fields);
        Map<String, FieldMetadata> fieldsByName = immutableFields.stream()
                .collect(Collectors.toUnmodifiableMap(FieldMetadata::name, Function.identity()));
        // only a delete sets the deletion date: the right to update is not the right to delete
        String deletionDate = annotation.softDelete() ? features.getSoftDelete().getAttributeName() : null;
        List<FieldMetadata> creatableFields = immutableFields.stream()
                .filter(field -> field.isAcceptedInCreate() && !field.name().equals(deletionDate)).toList();
        List<FieldMetadata> updatableFields = immutableFields.stream()
                .filter(field -> field.isAcceptedInUpdate() && !field.name().equals(deletionDate)).toList();
        List<FieldMetadata> visibleFields = immutableFields.stream()
                .filter(FieldMetadata::isVisibleInResponse).toList();
        List<FieldMetadata> exportableFields = immutableFields.stream()
                .filter(FieldMetadata::isVisibleInExport).toList();

        List<RelationMetadata> immutableRelations = Collections.unmodifiableList(relations);
        Map<String, RelationMetadata> relationsByName = immutableRelations.stream()
                .collect(Collectors.toUnmodifiableMap(RelationMetadata::name, Function.identity()));

        if (tenantField != null) {
            boolean hasTenantJavaField = immutableFields.stream()
                    .anyMatch(f -> f.name().equals(tenantField));
            if (!hasTenantJavaField) {
                throw new IllegalStateException(
                        "@FlashEntity(tenantField) on " + clazz.getName() + " references field '" + tenantField
                                + "' which does not exist on the entity");
            }
        }

        String scopeField = annotation.scopeField().isEmpty() ? null : annotation.scopeField();
        if (scopeField != null && immutableFields.stream()
                .noneMatch(f -> f.name().equals(scopeField) && !relationsByName.containsKey(scopeField))) {
            throw new IllegalStateException("@FlashEntity(scopeField) on " + clazz.getName()
                    + " must name a plain column of the entity, got '" + scopeField + "'");
        }

        String lookupFieldName = annotation.lookupField().isEmpty() ? null : annotation.lookupField();
        Class<?> lookupFieldType = null;
        if (lookupFieldName != null) {
            FieldMetadata lookupMeta = fieldsByName.get(lookupFieldName);
            if (lookupMeta == null) {
                throw new IllegalStateException(
                        "@FlashEntity on " + clazz.getName() + " specifies lookupField='" + lookupFieldName
                                + "' which does not exist on the entity");
            }
            lookupFieldType = lookupMeta.type();
        }

        List<ManyToOneDescriptor> manyToOneDescriptors = new ArrayList<>();
        for (RelationMetadata rel : immutableRelations) {
            if (rel.type() == RelationMetadata.RelationType.MANY_TO_ONE) {
                String fkFieldName = rel.name() + "Id";
                Class<?> targetEntity = rel.targetEntity();
                Class<?> targetIdType = extractIdType(targetEntity);
                Field relationField = rel.javaField();
                manyToOneDescriptors.add(new ManyToOneDescriptor(fkFieldName, relationField, targetEntity, targetIdType));
            }
        }
        Map<String, ManyToOneDescriptor> manyToOneByFkName = manyToOneDescriptors.stream()
                .collect(Collectors.toUnmodifiableMap(ManyToOneDescriptor::fkFieldName, Function.identity()));

        // Owner-based access control
        FlashSecured securedAnnotation = clazz.getAnnotation(FlashSecured.class);
        String ownerFieldName = null;
        Field ownerJavaField = null;
        boolean ownerFieldIsRelation = false;
        String[] ownerAdminRoles = new String[0];
        boolean ownerReads = securedAnnotation != null && securedAnnotation.ownerReads();
        if (ownerReads && securedAnnotation.ownerField().isEmpty()) {
            throw new IllegalStateException(
                    "@FlashSecured on " + clazz.getName() + " has ownerReads=true without an ownerField");
        }

        if (securedAnnotation != null && !securedAnnotation.ownerField().isEmpty()) {
            ownerFieldName = securedAnnotation.ownerField();
            ownerAdminRoles = securedAnnotation.ownerAdminRoles();

            // Check if it's a relation field
            RelationMetadata ownerRelation = relationsByName.get(ownerFieldName);
            if (ownerRelation != null) {
                ownerFieldIsRelation = true;
                ownerJavaField = ownerRelation.javaField();
                ownerJavaField.setAccessible(true);
            } else {
                // Check scalar fields
                FieldMetadata ownerScalar = fieldsByName.get(ownerFieldName);
                if (ownerScalar != null) {
                    ownerJavaField = ownerScalar.javaField();
                } else {
                    throw new IllegalStateException(
                            "@FlashSecured on " + clazz.getName() + " specifies ownerField='"
                                    + ownerFieldName + "' which does not exist on the entity");
                }
            }
        }

        // Current user field auto-injection
        String currentUserFieldName = annotation.currentUserField().isEmpty() ? null : annotation.currentUserField();
        Field currentUserJavaField = null;
        boolean currentUserFieldIsRelation = false;
        Class<?> currentUserTargetEntity = null;
        Class<?> currentUserTargetIdType = null;

        if (currentUserFieldName != null) {
            RelationMetadata curUserRelation = relationsByName.get(currentUserFieldName);
            if (curUserRelation != null) {
                currentUserFieldIsRelation = true;
                currentUserJavaField = curUserRelation.javaField();
                currentUserJavaField.setAccessible(true);
                currentUserTargetEntity = curUserRelation.targetEntity();
                currentUserTargetIdType = extractIdType(currentUserTargetEntity);
            } else {
                FieldMetadata curUserScalar = fieldsByName.get(currentUserFieldName);
                if (curUserScalar != null) {
                    currentUserJavaField = curUserScalar.javaField();
                } else {
                    throw new IllegalStateException(
                            "@FlashEntity on " + clazz.getName() + " specifies currentUserField='"
                                    + currentUserFieldName + "' which does not exist on the entity");
                }
            }
        }

        return new EntityMetadata(
                clazz, clazz.getSimpleName(), path,
                pkField.name(), pkField.type(),
                annotation.softDelete(), auditEnabled, auditTrackFields,
                features.getCache().isEnabled() && annotation.cache(), annotation.cacheTtl(),
                features.getRateLimit().isEnabled() && annotation.rateLimit(), annotation.rateLimitRequests(), annotation.rateLimitWindow(),
                tenantField, scopeField, lookupFieldName, lookupFieldType,
                ops, immutableFields, fieldsByName,
                creatableFields, updatableFields, visibleFields, exportableFields, pkField,
                immutableRelations, relationsByName,
                manyToOneDescriptors, manyToOneByFkName,
                ownerFieldName, ownerJavaField, ownerFieldIsRelation, ownerAdminRoles, ownerReads,
                currentUserFieldName, currentUserJavaField, currentUserFieldIsRelation,
                currentUserTargetEntity, currentUserTargetIdType,
                webhookEnabled, webhookEvents, maxRecords,
                features.getExport().isEnabled() && annotation.export(),
                features.getBulk().isEnabled() && annotation.bulk(),
                annotation.websocket(),
                features.getImport().isEnabled() && annotation.importable()
                        && ops.contains(CrudOperation.CREATE),
                agentOperations(annotation, ops)
        );
    }

    private static Set<CrudOperation> agentOperations(FlashEntity annotation, Set<CrudOperation> allowed) {
        return Arrays.stream(annotation.mcp()).map(op -> CrudOperation.valueOf(op.trim().toUpperCase(java.util.Locale.ROOT)))
                .filter(allowed::contains).collect(Collectors.toUnmodifiableSet());
    }

    private static Class<?> extractIdType(Class<?> entityClass) {
        for (Field field : collectInstanceFields(entityClass)) {
            if (field.isAnnotationPresent(jakarta.persistence.Id.class)) {
                return field.getType();
            }
        }
        return Long.class; // fallback
    }

    private static RelationMetadata buildRelationMetadata(Field field) {
        RelationMetadata.RelationType type = null;
        String mappedBy = "";
        Class<?> target = null;

        if (field.isAnnotationPresent(ManyToOne.class)) {
            type = RelationMetadata.RelationType.MANY_TO_ONE;
            target = field.getType();
        } else if (field.isAnnotationPresent(OneToOne.class)) {
            type = RelationMetadata.RelationType.ONE_TO_ONE;
            mappedBy = field.getAnnotation(OneToOne.class).mappedBy();
            target = field.getType();
        } else if (field.isAnnotationPresent(OneToMany.class)) {
            type = RelationMetadata.RelationType.ONE_TO_MANY;
            mappedBy = field.getAnnotation(OneToMany.class).mappedBy();
            target = resolveCollectionType(field);
        } else if (field.isAnnotationPresent(ManyToMany.class)) {
            type = RelationMetadata.RelationType.MANY_TO_MANY;
            mappedBy = field.getAnnotation(ManyToMany.class).mappedBy();
            target = resolveCollectionType(field);
        }

        if (type == null) return null;
        return new RelationMetadata(field.getName(), type, target, mappedBy, field);
    }

    private static Class<?> resolveCollectionType(Field field) {
        Type generic = field.getGenericType();
        if (generic instanceof ParameterizedType pt) {
            Type[] args = pt.getActualTypeArguments();
            if (args.length > 0 && args[0] instanceof Class<?> c) {
                return c;
            }
        }
        return Object.class;
    }

    private static FieldMetadata buildFieldMetadata(Field field) {
        boolean isPk = field.isAnnotationPresent(Id.class);
        boolean isAutoGenerated = isPk && field.isAnnotationPresent(GeneratedValue.class);
        boolean isHidden = field.isAnnotationPresent(FlashHidden.class);
        boolean isReadOnly = field.isAnnotationPresent(FlashReadOnly.class)
                || field.isAnnotationPresent(FlashCounter.class);
        boolean isWriteOnly = field.isAnnotationPresent(FlashWriteOnly.class);
        boolean isPassword = isWriteOnly && field.getAnnotation(FlashWriteOnly.class).password();
        boolean isExportExcluded = field.isAnnotationPresent(FlashExportExclude.class);

        Column col = field.getAnnotation(Column.class);
        boolean nullable = col == null || col.nullable();
        boolean insertable = col == null || col.insertable();
        boolean updatable = col == null || col.updatable();
        Integer maxLength = (col != null && col.length() != 255) ? col.length() : null;

        return new FieldMetadata(
                field.getName(), field.getType(),
                isPk, isAutoGenerated, isHidden, isReadOnly, isWriteOnly, isPassword, isExportExcluded,
                nullable, insertable, updatable, maxLength, field
        );
    }

    private static Set<CrudOperation> resolveOperations(FlashEntity annotation) {
        if (annotation.readonly()) {
            return EnumSet.of(CrudOperation.LIST, CrudOperation.READ);
        }
        if (annotation.only().length > 0) {
            EnumSet<CrudOperation> ops = EnumSet.noneOf(CrudOperation.class);
            for (String op : annotation.only()) {
                ops.add(CrudOperation.valueOf(op.toUpperCase()));
            }
            return Collections.unmodifiableSet(ops);
        }
        if (annotation.exclude().length > 0) {
            EnumSet<CrudOperation> ops = EnumSet.allOf(CrudOperation.class);
            for (String op : annotation.exclude()) {
                ops.remove(CrudOperation.valueOf(op.toUpperCase()));
            }
            return Collections.unmodifiableSet(ops);
        }
        return EnumSet.allOf(CrudOperation.class);
    }

    private static List<Field> collectInstanceFields(Class<?> clazz) {
        List<Field> fields = new ArrayList<>();
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Field f : current.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && !Modifier.isTransient(f.getModifiers())) {
                    fields.add(f);
                }
            }
            current = current.getSuperclass();
        }
        return fields;
    }

    public static List<CounterDescriptor> collectCounterDescriptors(List<EntityMetadata> entities) {
        List<CounterDescriptor> descriptors = new ArrayList<>();
        Map<Class<?>, EntityMetadata> byClass = new HashMap<>();
        for (EntityMetadata meta : entities) {
            byClass.put(meta.entityClass(), meta);
        }

        for (EntityMetadata meta : entities) {
            for (Field field : collectInstanceFields(meta.entityClass())) {
                FlashCounter counter = field.getAnnotation(FlashCounter.class);
                if (counter == null) continue;

                Class<?> sourceEntity = counter.source();
                String relationName = counter.relation();

                EntityMetadata sourceMeta = byClass.get(sourceEntity);
                if (sourceMeta == null) {
                    throw new IllegalStateException(
                            "@FlashCounter on " + meta.entityClass().getName() + "." + field.getName()
                                    + " references source " + sourceEntity.getName()
                                    + " which is not a @FlashEntity");
                }

                RelationMetadata sourceRelation = sourceMeta.relationsByName().get(relationName);
                if (sourceRelation == null) {
                    throw new IllegalStateException(
                            "@FlashCounter on " + meta.entityClass().getName() + "." + field.getName()
                                    + " references relation '" + relationName + "' on "
                                    + sourceEntity.getSimpleName() + " which does not exist");
                }

                if (sourceRelation.type() != RelationMetadata.RelationType.MANY_TO_ONE) {
                    throw new IllegalStateException(
                            "@FlashCounter relation '" + relationName + "' on "
                                    + sourceEntity.getSimpleName() + " must be @ManyToOne");
                }

                Field relationJavaField = sourceRelation.javaField();
                relationJavaField.setAccessible(true);

                descriptors.add(new CounterDescriptor(
                        meta.entityClass(), field.getName(),
                        sourceEntity, relationName, relationJavaField));
            }
        }
        return descriptors;
    }

    private static String pluralize(String name) {
        String lower = name.substring(0, 1).toLowerCase() + name.substring(1);
        if (lower.endsWith("y") && !lower.endsWith("ey") && !lower.endsWith("ay") && !lower.endsWith("oy")) {
            return lower.substring(0, lower.length() - 1) + "ies";
        }
        if (lower.endsWith("s") || lower.endsWith("x") || lower.endsWith("z")
                || lower.endsWith("sh") || lower.endsWith("ch")) {
            return lower + "es";
        }
        return lower + "s";
    }
}
