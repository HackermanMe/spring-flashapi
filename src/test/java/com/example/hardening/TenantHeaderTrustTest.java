package com.example.hardening;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantHeaderTrustTest {

    /** The default tenant comes from a header any client can set: an application must opt in to that. */
    @Test
    void multiTenantApplicationDoesNotStartWithAnUntrustedHeaderTenant() {
        assertThatThrownBy(() -> SpringApplication.run(ConsumerApp.class,
                "--server.port=0",
                "--spring.datasource.url=jdbc:h2:mem:trust",
                "--flashapi.tenant.trust-header=false").close())
                .hasStackTraceContaining("flashapi.tenant.trust-header");
    }
}
