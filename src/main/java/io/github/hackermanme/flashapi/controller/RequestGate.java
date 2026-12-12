package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.ratelimit.FlashRateLimiter;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.security.SecurityResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.util.Map;
import java.util.function.Supplier;

/** What every request goes through before reaching data: tenant, data scope, permission, rate limit. */
public final class RequestGate {

    interface Action {
        ResponseEntity<?> run() throws IOException;
    }

    private final RequestPartition partition;
    private final SecurityEvaluator securityEvaluator;
    private final FlashRateLimiter rateLimiter;
    private final boolean multiTenant;

    /** @param multiTenant whether the application has multi-tenant entities */
    public RequestGate(RequestPartition partition, SecurityEvaluator securityEvaluator, FlashRateLimiter rateLimiter,
                       boolean multiTenant) {
        this.partition = partition;
        this.securityEvaluator = securityEvaluator;
        this.rateLimiter = rateLimiter;
        this.multiTenant = multiTenant;
    }

    /** For an entity, under its own rules. */
    ResponseEntity<?> pass(EntityMetadata meta, CrudOperation operation, HttpServletRequest request,
                           HttpServletResponse response, Action action) throws IOException {
        return pass(request, meta.isMultiTenant(), () -> securityEvaluator.evaluate(meta, operation),
                () -> tooMany(meta, request, response) ? rateLimited(meta) : action.run());
    }

    /** For an application dataset: nothing but its permission tells who may use it. */
    ResponseEntity<?> pass(String permission, HttpServletRequest request, Action action) throws IOException {
        return pass(request, multiTenant, () -> securityEvaluator.evaluateRoles(permission), action);
    }

    private ResponseEntity<?> pass(HttpServletRequest request, boolean tenantRequired,
                                   Supplier<SecurityResult> access, Action action) throws IOException {
        try {
            if (!partition.enter(request, tenantRequired)) {
                return error(HttpStatus.BAD_REQUEST, "Tenant context required");
            }
            return switch (access.get()) {
                case UNAUTHENTICATED -> error(HttpStatus.UNAUTHORIZED, "Authentication required");
                case FORBIDDEN -> error(HttpStatus.FORBIDDEN, "Access denied");
                case ALLOWED -> action.run();
            };
        } finally {
            partition.leave();
        }
    }

    private boolean tooMany(EntityMetadata meta, HttpServletRequest request, HttpServletResponse response) {
        // X-Forwarded-For is client-controlled; behind a proxy set server.forward-headers-strategy
        String client = request.getRemoteAddr();
        if (!rateLimiter.isAllowed(meta, client)) return true;
        int remaining = rateLimiter.getRemainingRequests(meta, client);
        if (remaining >= 0) {
            response.setIntHeader("X-RateLimit-Limit", meta.rateLimitRequests());
            response.setIntHeader("X-RateLimit-Remaining", remaining);
            response.setIntHeader("X-RateLimit-Reset", meta.rateLimitWindow());
        }
        return false;
    }

    private static ResponseEntity<?> rateLimited(EntityMetadata meta) {
        int window = meta.rateLimitWindow();
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(window))
                .header("X-RateLimit-Limit", String.valueOf(meta.rateLimitRequests()))
                .header("X-RateLimit-Remaining", "0")
                .header("X-RateLimit-Reset", String.valueOf(window))
                .body(Map.of("error", "Rate limit exceeded", "status", 429, "retryAfter", window));
    }

    static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("status", status.value(), "error", message));
    }
}
