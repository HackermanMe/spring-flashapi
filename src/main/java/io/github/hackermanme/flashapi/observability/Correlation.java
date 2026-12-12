package io.github.hackermanme.flashapi.observability;

import org.slf4j.MDC;

/** The id that ties together what one request leaves in logs, errors, audit and webhooks. */
public final class Correlation {

    static final String MDC_KEY = "correlationId";
    /** Where Micrometer Tracing puts the id of the current trace. */
    private static final String TRACE_KEY = "traceId";

    private Correlation() {}

    /** The trace id when the application is traced, otherwise the correlation id; null outside a request. */
    public static String current() {
        String trace = MDC.get(TRACE_KEY);
        return trace != null && !trace.isBlank() ? trace : MDC.get(MDC_KEY);
    }
}
