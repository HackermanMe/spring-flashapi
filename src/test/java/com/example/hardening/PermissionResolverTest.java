package com.example.hardening;

import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.security.PermissionResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(classes = {ConsumerApp.class, PermissionResolverTest.Directory.class},
        properties = "spring.datasource.url=jdbc:h2:mem:perm;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class PermissionResolverTest {

    static final Map<String, List<String>> GRANTS = new ConcurrentHashMap<>();
    static final AtomicInteger CALLS = new AtomicInteger();

    @TestConfiguration
    static class Directory {
        @Bean
        PermissionResolver permissions() {
            return principal -> {
                CALLS.incrementAndGet();
                if ("mallory".equals(principal.getName())) throw new IllegalStateException("directory down");
                return GRANTS.getOrDefault(principal.getName() + "@" + TenantContext.get(),
                        GRANTS.getOrDefault(principal.getName(), List.of()));
            };
        }
    }

    @Autowired MockMvc mvc;

    private int status(MockHttpServletRequestBuilder request, String username, String... roles) throws Exception {
        return mvc.perform(request.with(user(username).roles(roles))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"x\"}"))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void eachOperationHasItsOwnPermission() throws Exception {
        GRANTS.put("reader", List.of("INVOICE_READ"));
        GRANTS.put("creator", List.of("INVOICE_CREATE"));
        GRANTS.put("editor", List.of("INVOICE_UPDATE"));
        GRANTS.put("remover", List.of("INVOICE_DELETE"));
        GRANTS.put("exporter", List.of("INVOICE_READ", "INVOICE_EXPORT"));

        assertThat(status(post("/api/invoices"), "reader")).isEqualTo(403);
        assertThat(status(post("/api/invoices"), "creator")).isEqualTo(201);
        assertThat(status(get("/api/invoices"), "creator")).isEqualTo(403);
        assertThat(status(get("/api/invoices"), "reader")).isEqualTo(200);
        assertThat(status(put("/api/invoices/1"), "creator")).isEqualTo(403);
        assertThat(status(put("/api/invoices/1"), "editor")).isNotEqualTo(403);
        assertThat(status(delete("/api/invoices/1"), "editor")).isEqualTo(403);
        assertThat(status(delete("/api/invoices/1"), "remover")).isNotEqualTo(403);
        assertThat(status(get("/api/invoices/export?format=csv"), "reader")).isEqualTo(403);
        assertThat(status(get("/api/invoices/export?format=csv"), "exporter")).isEqualTo(200);
    }

    @Test
    void theResolverReplacesTokenRoles() throws Exception {
        GRANTS.put("promoted", List.of("ADMIN"));

        assertThat(status(get("/api/payrolls"), "promoted", "USER")).isEqualTo(200);
        assertThat(status(get("/api/payrolls"), "revoked", "ADMIN")).isEqualTo(403);
    }

    @Test
    void aFailingResolverDeniesAccess() throws Exception {
        assertThat(status(get("/api/payrolls"), "mallory", "ADMIN")).isEqualTo(403);
    }

    @Test
    void anAnswerGivenInOneTenantIsNotReusedInAnother() throws Exception {
        GRANTS.put("consultant@own", List.of("ADMIN"));

        assertThat(status(get("/api/payrolls").header("X-Tenant-Id", "own"), "consultant")).isEqualTo(200);
        assertThat(status(get("/api/payrolls").header("X-Tenant-Id", "client"), "consultant")).isEqualTo(403);
    }

    @Test
    void answersAreCached() throws Exception {
        GRANTS.put("cached", List.of("ADMIN"));
        int before = CALLS.get();

        status(get("/api/payrolls"), "cached");
        status(get("/api/payrolls"), "cached");

        assertThat(CALLS.get() - before).isEqualTo(1);
    }
}
