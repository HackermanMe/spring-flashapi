package io.github.hackermanme.flashapi.service;

import java.util.Map;
import java.util.Optional;

/**
 * Writes of one entity handled by the application, reads staying generated. Annotate the bean
 * with {@code @FlashService(Entity.class)}. To take over reads as well, implement
 * {@link FlashCrudOperations}.
 *
 * <p>FlashAPI still confines these writes to the caller's tenant and data scope: {@code data}
 * comes with the tenant filled in, and {@code update}, {@code delete} and {@code restore} are
 * only called for records the caller can see.
 *
 * @param <T>  the entity type
 * @param <ID> the primary key type
 */
public interface FlashWriteOperations<T, ID> {

    T create(Map<String, Object> data);

    Optional<T> update(ID id, Map<String, Object> data);

    boolean delete(ID id);

    default boolean restore(ID id) {
        return false;
    }
}
