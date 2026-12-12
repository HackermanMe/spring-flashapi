package io.github.hackermanme.flashapi.tenant;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Reads the tenant from a claim of the authenticated token. Request headers are never
 * consulted, so a client cannot choose its tenant.
 */
public final class JwtClaimTenantResolver implements TenantResolver {

    private final String claim;

    public JwtClaimTenantResolver(String claim) {
        this.claim = claim;
    }

    @Override
    public String resolve(HttpServletRequest request) {
        return TokenClaims.get(claim);
    }
}
