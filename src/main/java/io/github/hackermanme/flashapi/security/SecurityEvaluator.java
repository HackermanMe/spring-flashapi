package io.github.hackermanme.flashapi.security;

import io.github.hackermanme.flashapi.registry.EntityFields;
import io.github.hackermanme.flashapi.tenant.OwnerContext.Reader;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import org.hibernate.proxy.HibernateProxy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class SecurityEvaluator {

    private static final String PERMIT_ALL = "permitAll";
    private static final String AUTHENTICATED = "authenticated";
    private static final int MAX_CACHED_USERS = 10_000;
    private static final Logger log = LoggerFactory.getLogger(SecurityEvaluator.class);

    private volatile FlashPrincipalResolver principalResolver;

    private volatile PermissionResolver permissionResolver;
    private volatile long permissionCacheMillis;
    private final Map<String, CachedPermissions> permissionCache = new ConcurrentHashMap<>();

    private record CachedPermissions(Collection<String> permissions, long expiresAt) {}

    public void setPermissionResolver(PermissionResolver resolver, int cacheSeconds) {
        this.permissionResolver = resolver;
        this.permissionCacheMillis = cacheSeconds * 1000L;
        permissionCache.clear();
    }

    /** Roles and permissions of this user: the {@link PermissionResolver} if any, else the token. */
    protected Collection<String> permissionsOf(java.security.Principal principal) {
        PermissionResolver resolver = this.permissionResolver;
        if (principal == null) return Set.of();
        if (resolver == null) return authoritiesOf(principal);

        long now = System.currentTimeMillis();
        // a resolver may answer differently in each tenant
        String key = TenantContext.get() + "\n" + principal.getName();
        CachedPermissions cached = permissionCache.get(key);
        if (cached != null && cached.expiresAt() > now) return cached.permissions();
        try {
            Collection<String> permissions = Set.copyOf(resolver.permissionsOf(principal));
            if (permissionCacheMillis > 0) {
                // ponytail: drops everything when full; an LRU if one instance ever serves that many users
                if (permissionCache.size() >= MAX_CACHED_USERS) permissionCache.clear();
                permissionCache.put(key, new CachedPermissions(permissions, now + permissionCacheMillis));
            }
            return permissions;
        } catch (RuntimeException e) {
            log.error("FlashAPI: PermissionResolver failed for '{}', access denied", principal.getName(), e);
            return Set.of();
        }
    }

    public void setPrincipalResolver(FlashPrincipalResolver resolver) {
        this.principalResolver = resolver;
    }

    public SecurityResult evaluate(EntityMetadata metadata, CrudOperation operation) {
        FlashSecured secured = metadata.resolvedEntityClass().getAnnotation(FlashSecured.class);
        if (secured == null) {
            return SecurityResult.ALLOWED;
        }

        // exporting needs read access first, then the export roles when declared
        if (operation == CrudOperation.EXPORT) {
            SecurityResult read = evaluate(metadata, CrudOperation.LIST);
            if (read != SecurityResult.ALLOWED || secured.export().length == 0) {
                return read;
            }
        }

        return evaluateRoles(resolveRoles(secured, operation));
    }

    /** Whether the current user holds one of these roles or permissions. */
    public SecurityResult evaluateRoles(String... requiredRoles) {
        if (requiredRoles.length == 1 && PERMIT_ALL.equals(requiredRoles[0])) {
            return SecurityResult.ALLOWED;
        }

        Object principal = getCurrentPrincipal();
        if (principal == null) {
            return SecurityResult.UNAUTHENTICATED;
        }

        if (requiredRoles.length == 0 || (requiredRoles.length == 1 && AUTHENTICATED.equals(requiredRoles[0]))) {
            return SecurityResult.ALLOWED;
        }

        return hasAny(getCurrentAuthorities(), requiredRoles) ? SecurityResult.ALLOWED : SecurityResult.FORBIDDEN;
    }

    /** Read access for a principal outside the request thread, e.g. a WebSocket session. */
    public boolean canRead(EntityMetadata metadata, java.security.Principal principal) {
        FlashSecured secured = metadata.resolvedEntityClass().getAnnotation(FlashSecured.class);
        if (secured == null) return true;
        String[] roles = resolveRoles(secured, CrudOperation.READ);
        if (roles.length == 1 && PERMIT_ALL.equals(roles[0])) return true;
        if (principal == null) return false;
        if (roles.length == 0 || (roles.length == 1 && AUTHENTICATED.equals(roles[0]))) return true;
        return hasAny(permissionsOf(principal), roles);
    }

    private static boolean hasAny(Collection<String> authorities, String[] requiredRoles) {
        for (String role : normalizeRoles(requiredRoles)) {
            if (authorities.contains(role) || authorities.contains("ROLE_" + role)) return true;
        }
        return false;
    }

    protected Collection<String> authoritiesOf(java.security.Principal principal) {
        return Set.of();
    }

    private String[] resolveRoles(FlashSecured secured, CrudOperation operation) {
        String[] specific = switch (operation) {
            case CREATE -> secured.create();
            case UPDATE -> secured.update();
            case DELETE -> secured.delete();
            case READ -> secured.read();
            case EXPORT -> secured.export();
            case LIST -> secured.list();
        };

        if (specific.length > 0) {
            return specific;
        }

        String[] group = switch (operation) {
            case CREATE, UPDATE, DELETE -> secured.write();
            case READ, LIST, EXPORT -> secured.read();
        };

        if (group.length > 0) {
            return group;
        }

        if (secured.roles().length > 0) {
            return secured.roles();
        }

        return new String[]{AUTHENTICATED};
    }

    public SecurityResult evaluateOwnership(EntityMetadata metadata, Object entity) {
        if (!metadata.hasOwnerField()) {
            return SecurityResult.ALLOWED;
        }

        Object principal = getCurrentPrincipal();
        if (principal == null) {
            return SecurityResult.UNAUTHENTICATED;
        }

        if (isOwnerAdmin(metadata)) {
            return SecurityResult.ALLOWED;
        }

        try {
            Field ownerField = metadata.ownerJavaField();
            Object ownerValue = EntityFields.read(ownerField, entity);

            if (ownerValue == null) {
                return SecurityResult.FORBIDDEN;
            }

            Object ownerIdentifier = extractOwnerIdentifier(metadata, ownerValue);
            if (ownerIdentifier == null) {
                return SecurityResult.FORBIDDEN;
            }

            Object principalIdentifier = resolvePrincipalIdentifier();
            if (principalIdentifier == null) {
                return SecurityResult.FORBIDDEN;
            }

            if (identifiersMatch(principalIdentifier, ownerIdentifier)) {
                return SecurityResult.ALLOWED;
            }
        } catch (IllegalAccessException e) {
            // Fail closed
        }

        return SecurityResult.FORBIDDEN;
    }

    /** Name of the authenticated user, null when there is none. */
    public String currentActor() {
        return getCurrentPrincipalName();
    }

    /** The current user, for the entities that only show their records to the owner. */
    public Reader currentReader() {
        if (getCurrentPrincipal() == null) return Reader.VISITOR;
        Object identifier = resolvePrincipalIdentifier();
        return new Reader(identifier == null ? null : identifier.toString(), Set.copyOf(getCurrentAuthorities()));
    }

    /** The same task, seen as run by the current user on whatever thread runs it. */
    public Runnable asCurrentUser(Runnable task) {
        return task;
    }

    /** Whether the current user may put this value in the owner field of a record. */
    public boolean mayAssignOwner(EntityMetadata metadata, Object ownerValue) {
        if (getCurrentPrincipal() == null) return false;
        return isOwnerAdmin(metadata) || identifiersMatch(resolvePrincipalIdentifier(), ownerValue);
    }

    private boolean isOwnerAdmin(EntityMetadata metadata) {
        String[] adminRoles = metadata.ownerAdminRoles();
        return adminRoles.length > 0 && hasAny(getCurrentAuthorities(), adminRoles);
    }

    private Object extractOwnerIdentifier(EntityMetadata metadata, Object ownerValue) throws IllegalAccessException {
        if (metadata.ownerFieldIsRelation()) {
            // known without loading the owner, which the closed session of the record could not do
            if (ownerValue instanceof HibernateProxy proxy) return proxy.getHibernateLazyInitializer().getIdentifier();
            Field idField = findIdField(ownerValue.getClass());
            if (idField == null) {
                return null;
            }
            return getIdViaGetter(ownerValue, idField);
        }
        return ownerValue;
    }

    protected Object resolvePrincipalIdentifier() {
        FlashPrincipalResolver resolver = this.principalResolver;
        if (resolver != null) {
            return resolvePrincipalViaResolver(resolver);
        }
        Object principal = getCurrentPrincipal();
        if (principal != null) {
            Field idField = findIdField(principal.getClass());
            if (idField != null) {
                try {
                    return getIdViaGetter(principal, idField);
                } catch (Exception ignored) {}
            }
        }
        return getCurrentPrincipalName();
    }

    protected Object resolvePrincipalViaResolver(FlashPrincipalResolver resolver) {
        return null;
    }

    private boolean identifiersMatch(Object principal, Object owner) {
        if (principal == null || owner == null) {
            return false;
        }
        if (principal.equals(owner)) {
            return true;
        }
        return principal.toString().equals(owner.toString());
    }

    protected String getCurrentPrincipalName() {
        Object principal = getCurrentPrincipal();
        return principal != null ? principal.toString() : null;
    }

    protected Object getCurrentPrincipal() {
        return null;
    }

    protected Collection<String> getCurrentAuthorities() {
        return Set.of();
    }

    private static String[] normalizeRoles(String[] roles) {
        List<String> normalized = null;
        for (int i = 0; i < roles.length; i++) {
            if (roles[i].contains(",")) {
                if (normalized == null) {
                    normalized = new ArrayList<>();
                    for (int j = 0; j < i; j++) normalized.add(roles[j]);
                }
                for (String part : roles[i].split(",")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty()) normalized.add(trimmed);
                }
            } else if (normalized != null) {
                normalized.add(roles[i]);
            }
        }
        return normalized != null ? normalized.toArray(String[]::new) : roles;
    }

    private static Object getIdViaGetter(Object entity, Field idField) throws IllegalAccessException {
        String fieldName = idField.getName();
        String getterName = "get" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
        try {
            java.lang.reflect.Method getter = entity.getClass().getMethod(getterName);
            return getter.invoke(entity);
        } catch (NoSuchMethodException e) {
            idField.setAccessible(true);
            return EntityFields.read(idField, entity);
        } catch (java.lang.reflect.InvocationTargetException e) {
            idField.setAccessible(true);
            return EntityFields.read(idField, entity);
        }
    }

    private static Field findIdField(Class<?> clazz) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Field f : current.getDeclaredFields()) {
                if (f.isAnnotationPresent(jakarta.persistence.Id.class)) {
                    return f;
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }
}
