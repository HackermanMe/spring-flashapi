package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.tenant.OwnerContext;
import io.github.hackermanme.flashapi.tenant.OwnerContext.Reader;
import io.github.hackermanme.flashapi.tenant.ScopeContext;
import io.github.hackermanme.flashapi.tenant.ScopeResolver;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Supplier;

/** Binds the caller's tenant, data scope and identity to the thread for the duration of a request. */
public final class RequestPartition {

    private final TenantResolver tenantResolver;
    private final ScopeResolver scopeResolver;
    private final Supplier<Reader> reader;

    /**
     * @param scopeResolver null when no entity declares a data scope
     * @param reader        null when no entity restricts its reads to the owners
     */
    public RequestPartition(TenantResolver tenantResolver, ScopeResolver scopeResolver, Supplier<Reader> reader) {
        this.tenantResolver = tenantResolver;
        this.scopeResolver = scopeResolver;
        this.reader = reader;
    }

    /** False when a tenant is required and the request has none; always call {@link #leave()} afterwards. */
    boolean enter(HttpServletRequest request, boolean tenantRequired) {
        String tenant = tenantResolver == null ? null : tenantResolver.resolve(request);
        if (tenant != null) TenantContext.set(tenant);
        else if (tenantRequired && tenantResolver != null) return false;
        if (scopeResolver != null) ScopeContext.set(scopeResolver.resolve(request));
        if (reader != null) OwnerContext.set(reader.get());
        return true;
    }

    void leave() {
        TenantContext.clear();
        ScopeContext.clear();
        OwnerContext.clear();
    }
}
