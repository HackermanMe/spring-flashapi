package io.github.hackermanme.flashapi.tenant;

import java.util.Collection;
import java.util.Set;

/**
 * Who reads the entities marked {@code @FlashSecured(ownerReads = true)}. Empty outside FlashAPI requests
 * (jobs, application code calling the services), where nothing is restricted.
 */
public final class OwnerContext {

    private static final ThreadLocal<Reader> CURRENT = new ThreadLocal<>();

    /** @param identifier what owner fields are compared with, null for a visitor, who owns nothing */
    public record Reader(String identifier, Set<String> authorities) {

        public static final Reader VISITOR = new Reader(null, Set.of());

        boolean holdsOneOf(String... roles) {
            for (String list : roles) {
                for (String role : list.split(",")) {
                    if (holds(authorities, role.trim())) return true;
                }
            }
            return false;
        }

        private static boolean holds(Collection<String> authorities, String role) {
            return !role.isEmpty() && (authorities.contains(role) || authorities.contains("ROLE_" + role));
        }
    }

    private OwnerContext() {}

    public static void set(Reader reader) {
        CURRENT.set(reader);
    }

    public static Reader get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
