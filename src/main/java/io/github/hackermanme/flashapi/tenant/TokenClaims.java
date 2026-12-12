package io.github.hackermanme.flashapi.tenant;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.ClaimAccessor;

/** Claims of the token behind the current request: a JWT or an OpenID Connect user. */
final class TokenClaims {

    private TokenClaims() {}

    /** The claim as a non-blank string, null when there is no token or no such claim. */
    static String get(String claim) {
        ClaimAccessor claims = current();
        String value = claims == null ? null : claims.getClaimAsString(claim);
        return value == null || value.isBlank() ? null : value;
    }

    /** The claim as the token holds it (string, list...), null when absent. */
    static Object raw(String claim) {
        ClaimAccessor claims = current();
        return claims == null ? null : claims.getClaims().get(claim);
    }

    private static ClaimAccessor current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) return null;
        return auth.getPrincipal() instanceof ClaimAccessor claims ? claims : null;
    }
}
