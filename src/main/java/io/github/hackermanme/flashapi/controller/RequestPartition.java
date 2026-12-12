package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.tenant.ScopeContext;
import io.github.hackermanme.flashapi.tenant.ScopeResolver;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import jakarta.servlet.http.HttpServletRequest;

/** Binds the caller's tenant and data scope to the thread for the duration of a request. */
public final class RequestPartition {

    private final TenantResolver tenantResolver;
    private final ScopeResolver scopeResolver;

    /** @param scopeResolver null when no entity declares a data scope */
    public RequestPartition(TenantResolver tenantResolver, ScopeResolver scopeResolver) {
        this.tenantResolver = tenantResolver;
        this.scopeResolver = scopeResolver;
    }

    /** False when a tenant is required and the request has none; always call {@link #leave()} afterwards. */
    boolean enter(HttpServletRequest request, boolean tenantRequired) {
        String tenant = tenantResolver == null ? null : tenantResolver.resolve(request);
        if (tenant != null) TenantContext.set(tenant);
        else if (tenantRequired && tenantResolver != null) return false;
        if (scopeResolver != null) ScopeContext.set(scopeResolver.resolve(request));
        return true;
    }

    void leave() {
        TenantContext.clear();
        ScopeContext.clear();
    }
}
