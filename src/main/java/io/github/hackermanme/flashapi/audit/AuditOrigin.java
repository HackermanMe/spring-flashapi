package io.github.hackermanme.flashapi.audit;

/** Says, in the audit entries of this thread, that the user did not act directly but through an agent. */
public final class AuditOrigin {

    private static final String PREFIX = "mcp: ";
    private static final ThreadLocal<String> AGENT = new ThreadLocal<>();

    private AuditOrigin() {}

    /** @param agent the name it gives itself */
    public static void set(String agent) {
        AGENT.set(PREFIX + agent);
    }

    public static void clear() {
        AGENT.remove();
    }

    /** What the entry keeps as user agent. A plain client cannot pass for an approved agent. */
    static String of(String userAgent) {
        String agent = AGENT.get();
        if (agent != null) return agent;
        return userAgent != null && userAgent.startsWith(PREFIX) ? "client " + userAgent : userAgent;
    }

    /** The agent behind an entry, empty when the user acted directly. */
    public static String via(AuditEntry entry) {
        String userAgent = entry.getUserAgent();
        return userAgent != null && userAgent.startsWith(PREFIX) ? userAgent : "";
    }
}
