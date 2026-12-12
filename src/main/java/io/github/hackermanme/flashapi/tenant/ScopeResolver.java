package io.github.hackermanme.flashapi.tenant;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Tells which data scopes (branch, site, region...) the current user may access.
 * Default: the {@code flashapi.scope.claim} claim of the token.
 */
public interface ScopeResolver {

    /** Never null: return {@link Scopes#none()} when nothing is allowed. */
    Scopes resolve(HttpServletRequest request);
}
