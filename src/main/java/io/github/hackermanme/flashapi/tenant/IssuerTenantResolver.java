package io.github.hackermanme.flashapi.tenant;

import jakarta.servlet.http.HttpServletRequest;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Derives the tenant from the token issuer, e.g. one Keycloak realm per tenant.
 * The pattern must match the whole issuer and capture a group named {@code tenant}.
 *
 * <p>The application's token decoder decides which issuers are trusted.
 */
public final class IssuerTenantResolver implements TenantResolver {

    private final Pattern pattern;

    public IssuerTenantResolver(String issuerPattern) {
        if (issuerPattern == null || !issuerPattern.contains("(?<tenant>")) {
            throw new IllegalArgumentException(
                    "FlashAPI: flashapi.tenant.issuer-pattern needs a (?<tenant>...) group, got: " + issuerPattern);
        }
        this.pattern = Pattern.compile(issuerPattern);
    }

    @Override
    public String resolve(HttpServletRequest request) {
        String issuer = TokenClaims.get("iss");
        if (issuer == null) return null;
        Matcher matcher = pattern.matcher(issuer);
        return matcher.matches() ? matcher.group("tenant") : null;
    }
}
