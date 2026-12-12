package com.example.hardening;

import io.github.hackermanme.flashapi.tenant.IssuerTenantResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ConsumerApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:tenantsource;DB_CLOSE_DELAY=-1",
        "flashapi.tenant.source=jwt-claim",
        "flashapi.tenant.claim=org"
})
@AutoConfigureMockMvc
class TenantSourceTest {

    @Autowired MockMvc mvc;

    private static TestingAuthenticationToken token(Map<String, Object> claims) {
        ClaimAccessor principal = () -> claims;
        return new TestingAuthenticationToken(principal, "n/a", "ROLE_USER");
    }

    private static RequestPostProcessor tokenOf(String tenant) {
        return authentication(token(Map.of("org", tenant)));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theHeaderCannotOverrideTheTokenTenant() throws Exception {
        mvc.perform(post("/api/documents").with(tokenOf("acme")).header("X-Tenant-Id", "globex")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"plan\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.tenantId").value("acme"));

        mvc.perform(get("/api/documents?name=plan").with(tokenOf("globex")).header("X-Tenant-Id", "acme"))
                .andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get("/api/documents?name=plan").with(tokenOf("acme")))
                .andExpect(jsonPath("$.meta.totalElements").value(1));
    }

    @Test
    void noTenantInTheTokenMeansNoAccess() throws Exception {
        mvc.perform(get("/api/documents").header("X-Tenant-Id", "acme")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/documents").with(user("alice")).header("X-Tenant-Id", "acme"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/documents").with(authentication(token(Map.of("org", " ")))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theIssuerCanNameTheTenant() {
        var resolver = new IssuerTenantResolver(".*/realms/(?<tenant>[^/]+)$");

        SecurityContextHolder.getContext()
                .setAuthentication(token(Map.of("iss", "https://id.example.com/realms/acme")));
        assertThat(resolver.resolve(new MockHttpServletRequest())).isEqualTo("acme");

        SecurityContextHolder.getContext()
                .setAuthentication(token(Map.of("iss", "https://elsewhere.example.com")));
        assertThat(resolver.resolve(new MockHttpServletRequest())).isNull();

        assertThatThrownBy(() -> new IssuerTenantResolver("no-group"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
