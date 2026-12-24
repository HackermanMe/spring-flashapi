package io.github.hackermanme.flashapi.registry;

import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;

import java.lang.reflect.Field;

/**
 * Describes a @ManyToOne relation for create/update resolution.
 * Enables accepting FK IDs in request bodies (e.g., "categoryId": 1)
 * and resolving them to managed entity references via EntityManager.getReference().
 *
 * @param fkFieldName  The FK field name in request body (e.g., "categoryId")
 * @param relationField The Java field on the entity (e.g., Product.category)
 * @param targetEntity  The target entity class (e.g., Category.class)
 * @param targetIdType  The ID type of the target entity (e.g., Long.class)
 */
public record ManyToOneDescriptor(
        String fkFieldName,
        Field relationField,
        Class<?> targetEntity,
        Class<?> targetIdType
) {
    /** Whether the record cannot be saved without it. */
    public boolean required() {
        ManyToOne many = relationField.getAnnotation(ManyToOne.class);
        OneToOne one = relationField.getAnnotation(OneToOne.class);
        JoinColumn column = relationField.getAnnotation(JoinColumn.class);
        return many != null && !many.optional() || one != null && !one.optional() || column != null && !column.nullable();
    }
}
