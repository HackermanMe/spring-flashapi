package io.github.hackermanme.flashapi.tenant;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.ClaimAccessor;

/** Claims of the token behind the current request: a JWT or an OpenID Connect user. */
final class TokenClaims {

    private TokenClaims() {}

    /** The claim as a non-blank string, null when there is no token or no such claim. */
    static String get(String claim) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) return null;
        if (!(auth.getPrincipal() instanceof ClaimAccessor claims)) return null;
        String value = claims.getClaimAsString(claim);
        return value == null || value.isBlank() ? null : value;
    }
}
