package io.github.hackermanme.flashapi.security;

import java.security.Principal;
import java.util.Collection;

/**
 * Tells which roles and permissions a user holds, when they do not all travel in the token:
 * declare a bean to read them from an authorization service or a database.
 *
 * <p>The answer replaces the token authorities everywhere FlashAPI checks a role
 * ({@code @FlashSecured}, owner admins, WebSocket subscriptions) and is cached for
 * {@code flashapi.permissions.cache-seconds}. If it throws, access is denied.
 */
public interface PermissionResolver {

    Collection<String> permissionsOf(Principal principal);
}
