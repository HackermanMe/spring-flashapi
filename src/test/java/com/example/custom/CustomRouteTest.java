package com.example.custom;

import com.example.custom.CustomApp.Events;
import com.example.custom.CustomApp.Ticket;
import io.github.hackermanme.flashapi.annotation.FlashRoute;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.service.FlashOperations;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.context.request.RequestContextHolder;
import support.WithMockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = CustomApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:custom;DB_CLOSE_DELAY=-1",
        "flashapi.tenant.trust-header=true"
})
@WithMockMvc
class CustomRouteTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired Events events;
    @Autowired FlashOperations flash;

    @BeforeEach
    void clean() {
        for (String table : List.of("ticket", "vault", "memo", "parcel")) jdbc.update("delete from " + table);
        jdbc.update("delete from flash_audit_log");
        events.heard.clear();
    }

    // --- custom services ---

    @Test
    void theWritesOfACustomServiceAreAuditedAndAnnounced() throws Exception {
        String item = "/api/memos/" + id(mvc.perform(json(post("/api/memos"), "{\"text\":\"a\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        mvc.perform(json(put(item), "{\"text\":\"b\"}")).andExpect(status().isOk());

        mvc.perform(get(item + "/history"))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].changes.text.from").value("a"))
                .andExpect(jsonPath("$.data[0].changes.text.to").value("b"));

        mvc.perform(delete(item)).andExpect(status().isNoContent());
        assertThat(actions("Memo")).containsExactly("CREATE", "UPDATE", "DELETE");
        assertThat(events.heard).containsExactly("Memo ENTITY_CREATED", "Memo ENTITY_UPDATED", "Memo ENTITY_DELETED");
    }

    @Test
    void aRefusedWriteOfACustomServiceLeavesNothing() throws Exception {
        mvc.perform(json(post("/api/memos"), "{\"text\":\"refused\"}")).andExpect(status().isBadRequest());

        assertThat(jdbc.queryForObject("select count(*) from memo", Integer.class)).isZero();
        assertThat(actions("Memo")).isEmpty();
        assertThat(events.heard).isEmpty();
    }

    @Test
    void aServiceBuiltOnTheGeneratedWritesIsNotAnnouncedTwice() throws Exception {
        String created = mvc.perform(json(post("/api/parcels"), "{\"label\":\"x\",\"reference\":\"forged\"}"))
                .andExpect(jsonPath("$.data.reference").value("P-x"))
                .andReturn().getResponse().getContentAsString();
        String item = "/api/parcels/" + id(created);
        mvc.perform(json(put(item), "{\"label\":\"y\"}")).andExpect(jsonPath("$.data.label").value("y"));
        mvc.perform(delete(item)).andExpect(status().isNoContent());

        assertThat(actions("Parcel")).containsExactly("CREATE", "UPDATE", "DELETE");
        assertThat(events.heard).hasSize(3);
    }

    // --- what an entity returned by a route shows ---

    @Test
    void anEntityReturnedByARouteKeepsItsHiddenAttributesBack() throws Exception {
        long id = ticket("acme", "ann");
        jdbc.update("update ticket set internal_note = 'secret', pin = '1234' where id = ?", id);

        mvc.perform(as(get("/api/tickets/" + id + "/raw"), "ann"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("t"))
                .andExpect(jsonPath("$.internalNote").doesNotExist()).andExpect(jsonPath("$.pin").doesNotExist());
        mvc.perform(as(get("/api/tickets/raw"), "ann"))
                .andExpect(jsonPath("$[0].title").value("t"))
                .andExpect(jsonPath("$[0].internalNote").doesNotExist()).andExpect(jsonPath("$[0].pin").doesNotExist());
        mvc.perform(as(get("/api/tickets/rawpage"), "ann"))
                .andExpect(jsonPath("$.content[0].title").value("t"))
                .andExpect(jsonPath("$.content[0].internalNote").doesNotExist())
                .andExpect(jsonPath("$.content[0].pin").doesNotExist());
    }

    @Test
    void theRoutesOfTheApplicationAreInTheOpenApiDocument() throws Exception {
        mvc.perform(get("/api/docs/openapi.json"))
                .andExpect(jsonPath("$.paths['/api/tickets/{id}/close'].post").exists())
                .andExpect(jsonPath("$.paths['/api/tickets/{id}/close'].post.responses.default").exists())
                .andExpect(jsonPath("$.paths['/plain/titles'].get.responses.default").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.Ticket.properties.title").exists())
                .andExpect(jsonPath("$.components.schemas.Ticket.properties.internalNote").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.Ticket.properties.pin").doesNotExist());
    }

    // --- custom routes ---

    @Test
    void aCustomRouteFollowsTheRulesOfItsEntity() throws Exception {
        long id = ticket("acme", "ann");
        String close = "/api/tickets/" + id + "/close";

        mvc.perform(post(close).header("X-Tenant-ID", "acme"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(post(close).header("X-Tenant-ID", "acme").with(user("ann").roles("USER")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(post(close).with(user("ann").roles("AGENT")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TENANT_REQUIRED"));
        mvc.perform(post(close).header("X-Tenant-ID", "acme").with(user("bob").roles("AGENT")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_OWNER"));
        mvc.perform(post(close).header("X-Tenant-ID", "globex").with(user("ann").roles("AGENT")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        assertThat(stored(id)).isEqualTo("OPEN");

        mvc.perform(post(close).header("X-Tenant-ID", "acme").with(user("ann").roles("AGENT")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        assertThat(stored(id)).isEqualTo("CLOSED");
        assertThat(actions("Ticket")).containsExactly("UPDATE");
        assertThat(events.heard).containsExactly("Ticket ENTITY_UPDATED");
        assertThat(TenantContext.get()).isNull();
    }

    @Test
    void aCustomRouteRefreshesTheCache() throws Exception {
        String item = "/api/tickets/" + ticket("acme", "ann");
        mvc.perform(as(get(item), "ann")).andExpect(jsonPath("$.data.status").value("OPEN"));
        mvc.perform(as(post(item + "/close"), "ann")).andExpect(status().isOk());
        mvc.perform(as(get(item), "ann")).andExpect(jsonPath("$.data.status").value("CLOSED"));
    }

    @Test
    void theApplicationCannotMoveARecordToAnotherTenantByMistake() throws Exception {
        long id = ticket("acme", "ann");
        mvc.perform(as(post("/api/tickets/" + id + "/steal"), "ann")).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select tenant_id from ticket where id = ?", String.class, id)).isEqualTo("acme");
    }

    @Test
    void aCreationKeepsTheTenantAndTheRecordLimit() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(as(post("/api/tickets/quick"), "ann")).andExpect(jsonPath("$.tenantId").value("acme"));
        }
        mvc.perform(as(post("/api/tickets/quick"), "ann")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RECORD_LIMIT_EXCEEDED"));
    }

    @Test
    void readsStayInTheTenant() throws Exception {
        ticket("acme", "ann");
        ticket("globex", "bob");
        mvc.perform(as(get("/api/tickets/titles"), "ann")).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void aRouteWithoutTheAnnotationCannotReadEveryTenant() {
        ticket("acme", "ann");
        assertThatThrownBy(() -> mvc.perform(as(get("/plain/titles"), "ann")))
                .rootCause().hasMessageContaining("@FlashRoute");
    }

    @Test
    void theRateLimitOfTheEntityApplies() throws Exception {
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/vault/open")).andExpect(status().isOk()).andExpect(header().exists("X-RateLimit-Limit"));
        }
        mvc.perform(post("/vault/open")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void anEntityMayHaveNoGeneratedRoute() throws Exception {
        for (String path : List.of("/api/vaults", "/api/vaults/1", "/api/vaults/export", "/api/vaults/bulk")) {
            mvc.perform(get(path)).andExpect(status().isNotFound());
        }
        mvc.perform(json(post("/api/vaults"), "{}")).andExpect(status().isNotFound());
    }

    @Controller
    static class Unchecked {
        @FlashRoute(entity = Ticket.class, operation = CrudOperation.DELETE)
        @PostMapping("/tickets/purge/{ticket}")
        void purge() { }
    }

    @Test
    void aRouteThatCannotCheckTheOwnerStopsTheStartup() {
        var application = new SpringApplicationBuilder(CustomApp.class, Unchecked.class);
        assertThatThrownBy(() -> application.run("--server.port=0", "--flashapi.tenant.trust-header=true",
                "--spring.datasource.url=jdbc:h2:mem:unchecked"))
                .hasMessageContaining("/tickets/purge/{ticket}").hasMessageContaining("{id}");
    }

    @Test
    void theApplicationKeepsItsOwnErrorHandlers() throws Exception {
        mvc.perform(as(get("/api/tickets/1/late"), "ann")).andExpect(status().isGone())
                .andExpect(content().string("too late"));
    }

    @Test
    void anAsynchronousRouteStaysInTheTenantAndLeavesNoneBehind() throws Exception {
        ticket("acme", "ann");
        ticket("globex", "bob");
        var started = mvc.perform(as(get("/api/tickets/later"), "ann")).andExpect(request().asyncStarted()).andReturn();
        assertThat(TenantContext.get()).isNull();
        mvc.perform(asyncDispatch(started)).andExpect(jsonPath("$.length()").value(1));
        assertThat(TenantContext.get()).isNull();
    }

    @Test
    void nothingIsAnnouncedWhenTheTransactionOfTheApplicationRollsBack() {
        assertThatThrownBy(() -> mvc.perform(post("/plain/boom")));
        assertThat(jdbc.queryForObject("select count(*) from vault", Integer.class)).isZero();
        assertThat(events.heard).isEmpty();
    }

    @Test
    void outsideARequestTheWholeTableIsReachable() {
        long id = ticket("acme", "ann");
        RequestContextHolder.resetRequestAttributes(); // Spring's test support binds a fake one
        assertThat(flash.find(Ticket.class, id)).isPresent();
        assertThat(flash.find(Ticket.class, String.valueOf(id))).isPresent();
        assertThatThrownBy(() -> flash.find(String.class, 1)).hasMessageContaining("@FlashEntity");
    }

    private long ticket(String tenant, String owner) {
        jdbc.update("insert into ticket(title, owner, tenant_id, status) values ('t', ?, ?, 'OPEN')", owner, tenant);
        return jdbc.queryForObject("select max(id) from ticket", Long.class);
    }

    private String stored(long id) {
        return jdbc.queryForObject("select status from ticket where id = ?", String.class, id);
    }

    private List<String> actions(String entity) {
        return jdbc.queryForList("select action from flash_audit_log where entity_type = ? order by id",
                String.class, entity);
    }

    private static String id(String response) {
        return response.replaceAll("(?s).*\"id\":(\\d+).*", "$1");
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String name) {
        return request.header("X-Tenant-ID", "acme").with(user(name).roles("AGENT"));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
