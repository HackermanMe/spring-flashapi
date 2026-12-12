package io.github.hackermanme.flashapi.export;

import java.util.Locale;

/** Declare a bean to print each tenant's identity on its PDF documents. */
public interface BrandingProvider {

    /** @param tenantId null when the application is not multi-tenant */
    Branding brandingFor(String tenantId, Locale locale);
}
