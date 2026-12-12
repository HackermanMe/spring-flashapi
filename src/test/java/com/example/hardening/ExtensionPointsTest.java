package com.example.hardening;

import com.example.hardening.AccessFixtures.Shipment;
import io.github.hackermanme.flashapi.annotation.FlashService;
import io.github.hackermanme.flashapi.audit.AuditService;
import io.github.hackermanme.flashapi.bulk.BulkHandler;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.exception.FlashExceptionHandler;
import io.github.hackermanme.flashapi.ratelimit.FlashRateLimiter;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.security.SpringSecurityEvaluator;
import io.github.hackermanme.flashapi.service.FlashWriteOperations;
import io.github.hackermanme.flashapi.tenant.ScopeResolver;
import io.github.hackermanme.flashapi.tenant.Scopes;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import io.github.hackermanme.flashapi.webhook.WebhookDispatcher;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {ConsumerApp.class, ExtensionPointsTest.Overrides.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:extension;DB_CLOSE_DELAY=-1",
        "flashapi.endpoints-only=true"
})
@AutoConfigureMockMvc
class ExtensionPointsTest {

    /** Business rules of the application: a shipment always starts as a draft. */
    @FlashService(Shipment.class)
    @Transactional
    static class ShipmentWrites implements FlashWriteOperations<Shipment, Long> {

        private final EntityManager entityManager;

        ShipmentWrites(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        @Override
        public Shipment create(Map<String, Object> data) {
            Shipment shipment = new Shipment();
            shipment.label = "draft " + data.get("label");
            shipment.tenantId = (String) data.get("tenantId");
            entityManager.persist(shipment);
            return shipment;
        }

        @Override
        public Optional<Shipment> update(Long id, Map<String, Object> data) {
            Shipment shipment = entityManager.find(Shipment.class, id);
            if (shipment == null) return Optional.empty();
            shipment.label = (String) data.get("label");
            return Optional.of(shipment);
        }

        @Override
        public boolean delete(Long id) {
            entityManager.remove(entityManager.find(Shipment.class, id));
            return true;
        }
    }

    @TestConfiguration
    static class Overrides {
        @Bean ShipmentWrites shipments(EntityManager em) { return new ShipmentWrites(em); }
        @Bean TenantResolver myTenant() { return request -> request.getHeader("X-Org"); }
        @Bean ScopeResolver myScopes() { return request -> Scopes.all(); }
        @Bean AuditService myAudit(EntityManager em) { return new AuditService(em, false); }
        @Bean SecurityEvaluator mySecurity() { return new SpringSecurityEvaluator(); }
        @Bean FlashExceptionHandler myErrors(ErrorMessages errors) { return new FlashExceptionHandler(errors); }
        @Bean BulkHandler myBulk(ErrorMessages errors) { return new BulkHandler(2, errors); }
        @Bean FlashRateLimiter myLimiter() { return new FlashRateLimiter(); }
        @Bean WebhookDispatcher myWebhooks() { return new WebhookDispatcher(List.of(), 0, 1); }
    }

    @Autowired MockMvc mvc;
    @Autowired ApplicationContext context;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;

    @Test
    void applicationBeansReplaceTheDefaults() {
        for (Class<?> type : List.of(TenantResolver.class, ScopeResolver.class, AuditService.class,
                SecurityEvaluator.class, FlashExceptionHandler.class, BulkHandler.class,
                FlashRateLimiter.class, WebhookDispatcher.class)) {
            assertThat(context.getBeanNamesForType(type)).singleElement().asString().startsWith("my");
        }
    }

    @Test
    void endpointsOnlyExposesNoWriteWithoutAnApplicationService() {
        List<String> writes = mapping.getHandlerMethods().keySet().stream()
                .filter(info -> info.getMethodsCondition().getMethods().stream().noneMatch(m -> m.name().equals("GET")))
                .flatMap(info -> info.getPatternValues().stream())
                .filter(path -> path.startsWith("/api/"))
                .distinct().toList();

        // ledgers have a FlashCrudOperations service, shipments a FlashWriteOperations one
        assertThat(writes).isNotEmpty()
                .allMatch(path -> path.startsWith("/api/shipments") || path.startsWith("/api/ledgers"));
    }

    @Test
    void readsStayGeneratedAndWritesStayInTheTenant() throws Exception {
        String response = mvc.perform(json(post("/api/shipments"), "{\"label\":\"a\",\"tenantId\":\"evil\"}", "acme"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.tenantId").value("acme"))
                .andReturn().getResponse().getContentAsString();
        String item = "/api/shipments/" + response.replaceAll(".*\"id\":(\\d+).*", "$1");

        mvc.perform(get("/api/shipments?label=draft a").header("X-Org", "acme"))
                .andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get("/api/shipments").header("X-Org", "globex"))
                .andExpect(jsonPath("$.meta.totalElements").value(0));

        mvc.perform(json(put(item), "{\"label\":\"b\"}", "globex")).andExpect(status().isNotFound());
        mvc.perform(delete(item).header("X-Org", "globex")).andExpect(status().isNotFound());
        mvc.perform(json(put(item), "{\"label\":\"b\"}", "acme")).andExpect(jsonPath("$.data.label").value("b"));
        mvc.perform(delete(item).header("X-Org", "acme")).andExpect(status().isNoContent());
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body, String org) {
        return request.header("X-Org", org).contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
