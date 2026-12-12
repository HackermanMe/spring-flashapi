package io.github.hackermanme.flashapi.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/** Keeps the correlation id sent by the caller, or creates one, for the logs and the response. */
public final class CorrelationFilter extends OncePerRequestFilter {

    /** The id ends up in logs and headers: nothing that could forge a line of either. */
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final String header;

    public CorrelationFilter(String header) {
        this.header = header;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String sent = request.getHeader(header);
        MDC.put(Correlation.MDC_KEY, sent != null && SAFE.matcher(sent).matches() ? sent : UUID.randomUUID().toString());
        try {
            response.setHeader(header, Correlation.current());
            chain.doFilter(request, response);
        } finally {
            MDC.remove(Correlation.MDC_KEY);
        }
    }
}
