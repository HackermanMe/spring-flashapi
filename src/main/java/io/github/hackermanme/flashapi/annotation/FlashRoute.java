package io.github.hackermanme.flashapi.annotation;

import io.github.hackermanme.flashapi.registry.CrudOperation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Gives a route of your own controller the rules of an entity: the tenant and the data scope of
 * the caller, the permissions and the owner of {@code @FlashSecured}, the rate limit, the record
 * limit, and the FlashAPI error format. Your own {@code @ExceptionHandler} methods still go first.
 *
 * <pre>{@code
 * @FlashRoute(entity = Order.class, operation = CrudOperation.UPDATE)
 * @PostMapping("/api/orders/{id}/ship")
 * Order ship(@PathVariable Long id) {
 *     return flash.update(Order.class, id, Map.of("status", "SHIPPED"));
 * }
 * }</pre>
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface FlashRoute {

    /** The {@code @FlashEntity} whose rules apply. */
    Class<?> entity();

    /** The operation whose permission is required. It may be one the entity does not generate. */
    CrudOperation operation();

    /**
     * Path variable holding the identifier of the record, checked against the owner on UPDATE and
     * DELETE. Set it to an empty string when the route changes no record in particular: it is then
     * up to the method to check the owners.
     */
    String id() default "id";
}
