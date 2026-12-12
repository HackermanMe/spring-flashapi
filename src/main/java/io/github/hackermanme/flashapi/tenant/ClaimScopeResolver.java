package io.github.hackermanme.flashapi.tenant;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Collection;

/**
 * Reads the allowed scopes from a token claim holding a list or a single value;
 * {@code *} means all of them. No token or no claim means no access.
 */
public final class ClaimScopeResolver implements ScopeResolver {

    private final String claim;

    public ClaimScopeResolver(String claim) {
        this.claim = claim;
    }

    @Override
    public Scopes resolve(HttpServletRequest request) {
        Object value = TokenClaims.raw(claim);
        if (value == null) return Scopes.none();
        Scopes scopes = value instanceof Collection<?> list ? Scopes.of(list) : Scopes.of(value.toString());
        return scopes.values().contains("*") ? Scopes.all() : scopes;
    }
}
