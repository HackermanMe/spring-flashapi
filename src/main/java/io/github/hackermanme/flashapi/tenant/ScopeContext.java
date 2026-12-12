package io.github.hackermanme.flashapi.tenant;

/**
 * Scopes of the request being served. Empty outside FlashAPI requests (jobs, application
 * code calling the services), where nothing is restricted.
 */
public final class ScopeContext {

    private static final ThreadLocal<Scopes> CURRENT = new ThreadLocal<>();

    private ScopeContext() {}

    public static void set(Scopes scopes) {
        CURRENT.set(scopes);
    }

    public static Scopes get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
