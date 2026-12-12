package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.ratelimit.FlashRateLimiter;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.security.SecurityResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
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
                () -> {
                    requireRate(meta, request, response);
                    return action.run();
                });
    }

    /** For an application dataset: nothing but its permission tells who may use it. */
    ResponseEntity<?> pass(String permission, HttpServletRequest request, Action action) throws IOException {
        return pass(request, multiTenant, () -> securityEvaluator.evaluateRoles(permission), action);
    }

    private ResponseEntity<?> pass(HttpServletRequest request, boolean tenantRequired,
                                   Supplier<SecurityResult> access, Action action) throws IOException {
        try {
            if (!partition.enter(request, tenantRequired)) {
                throw new FlashApiException(ErrorCode.TENANT_REQUIRED);
            }
            return switch (access.get()) {
                case UNAUTHENTICATED -> throw new FlashApiException(ErrorCode.AUTHENTICATION_REQUIRED);
                case FORBIDDEN -> throw new FlashApiException(ErrorCode.ACCESS_DENIED);
                case ALLOWED -> action.run();
            };
        } finally {
            partition.leave();
        }
    }

    private void requireRate(EntityMetadata meta, HttpServletRequest request, HttpServletResponse response) {
        // X-Forwarded-For is client-controlled; behind a proxy set server.forward-headers-strategy
        String client = request.getRemoteAddr();
        boolean allowed = rateLimiter.isAllowed(meta, client);
        int remaining = allowed ? rateLimiter.getRemainingRequests(meta, client) : 0;
        if (remaining >= 0) {
            response.setIntHeader("X-RateLimit-Limit", meta.rateLimitRequests());
            response.setIntHeader("X-RateLimit-Remaining", remaining);
            response.setIntHeader("X-RateLimit-Reset", meta.rateLimitWindow());
        }
        if (!allowed) {
            response.setIntHeader("Retry-After", meta.rateLimitWindow());
            throw new FlashApiException(ErrorCode.RATE_LIMITED).with("retryAfter", meta.rateLimitWindow());
        }
    }
}
