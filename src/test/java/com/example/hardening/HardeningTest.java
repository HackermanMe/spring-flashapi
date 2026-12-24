package com.example.hardening;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ConsumerApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:hardening;DB_CLOSE_DELAY=-1",
        "flashapi.idempotency.enabled=true",
        "flashapi.dashboard.enabled=true",
        "flashapi.health.enabled=true",
        "flashapi.default-page-size=2",
        "flashapi.max-page-size=3"
})
@WithMockMvc
class HardeningTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final RequestPostProcessor ALICE = user("alice").roles("USER");
    private static final RequestPostProcessor BOB = user("bob").roles("USER");
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    // ---- helpers ----

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private long create(String path, String payload, RequestPostProcessor who, String tenant) throws Exception {
        MockHttpServletRequestBuilder request = json(post(path), payload);
        if (who != null) request.with(who);
        if (tenant != null) request.header("X-Tenant-Id", tenant);
        return body(mvc.perform(request).andExpect(status().isCreated())).at("/data/id").asLong();
    }

    // ---- bulk, ownership, custom services ----

    @Test
    void bulkUpdateAndDeleteCannotTouchSomeoneElsesRecord() throws Exception {
        long id = create("/api/notes", "{\"title\":\"mine\",\"ownerId\":\"alice\"}", ALICE, null);

        mvc.perform(json(put("/api/notes/bulk"), "[{\"id\":" + id + ",\"title\":\"hacked\"}]").with(BOB))
                .andExpect(jsonPath("$.meta.succeeded").value(0));
        mvc.perform(json(delete("/api/notes/bulk"), "[" + id + "]").with(BOB))
                .andExpect(jsonPath("$.meta.succeeded").value(0));

        mvc.perform(get("/api/notes/" + id).with(ALICE))
                .andExpect(jsonPath("$.data.title").value("mine"));
        mvc.perform(json(put("/api/notes/bulk"), "[{\"id\":" + id + ",\"title\":\"still mine\"}]").with(ALICE))
                .andExpect(jsonPath("$.meta.succeeded").value(1));
    }

    @Test
    void restoreRequiresOwnership() throws Exception {
        long id = create("/api/notes", "{\"title\":\"trash\",\"ownerId\":\"alice\"}", ALICE, null);
        mvc.perform(delete("/api/notes/" + id).with(ALICE)).andExpect(status().isNoContent());

        mvc.perform(post("/api/notes/" + id + "/restore").with(BOB)).andExpect(status().isForbidden());
        mvc.perform(post("/api/notes/" + id + "/restore").with(ALICE)).andExpect(status().isNoContent());
    }

    @Test
    void bulkCreateGoesThroughTheCustomService() throws Exception {
        mvc.perform(json(post("/api/ledgers/bulk"), "[{\"memo\":\"bad\",\"amount\":-1}]"))
                .andExpect(jsonPath("$.meta.succeeded").value(0));
    }

    @Test
    void bulkPassesTypedIdsToTheCustomService() throws Exception {
        long id = create("/api/ledgers", "{\"memo\":\"typed\",\"amount\":1}", null, null);

        mvc.perform(json(put("/api/ledgers/bulk"), "[{\"id\":" + id + ",\"memo\":\"typed\"}]"))
                .andExpect(jsonPath("$.meta.succeeded").value(1));
    }

    @Test
    void exportGoesThroughTheCustomService() throws Exception {
        create("/api/ledgers", "{\"memo\":\"internal\",\"amount\":1}", null, null);

        mvc.perform(get("/api/ledgers/export?format=csv"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("internal"))));
    }

    @Test
    void csvCellsCannotStartAFormula() throws Exception {
        create("/api/ledgers", "{\"memo\":\"=1+1\",\"amount\":2}", null, null);
        create("/api/ledgers", "{\"memo\":\"refund\",\"amount\":-5}", null, null);

        mvc.perform(get("/api/ledgers/export?format=csv"))
                .andExpect(content().string(containsString("'=1+1")))
                .andExpect(content().string(not(containsString("'-5"))));
    }

    // ---- hidden fields ----

    @Test
    void hiddenAndWriteOnlyFieldsCannotBeQueried() throws Exception {
        long account = create("/api/accounts",
                "{\"login\":\"carol\",\"password\":\"hunter2\"}", null, null);
        jdbc.update("UPDATE account SET api_token = 'tok-123' WHERE id = ?", account);
        create("/api/teams", "{\"name\":\"t-hidden\",\"accountId\":" + account + "}", null, null);

        // right or wrong, the answer must not depend on the secret
        for (String filter : List.of("password.startswith=zzz", "apiToken=tok-123", "apiToken=nope")) {
            mvc.perform(get("/api/accounts?login=carol&" + filter)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("UNKNOWN_FILTER"));
        }
        mvc.perform(get("/api/accounts?search=hunter2"))
                .andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get("/api/accounts?search=tok-123"))
                .andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get("/api/accounts?sort=password")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/teams?name=t-hidden&account.password.startswith=zzz")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FILTER"));
    }

    // ---- relations ----

    @Test
    void expandAndRelationFiltersRespectTheTargetSecurity() throws Exception {
        long payroll = create("/api/payrolls", "{\"amount\":\"9000\"}", BOSS, null);
        long team = create("/api/teams", "{\"name\":\"t-pay\",\"payrollId\":" + payroll + "}", null, null);

        mvc.perform(get("/api/teams/" + team + "?expand=payroll"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payroll").doesNotExist());
        for (String amount : List.of("zzz", "9000")) {
            mvc.perform(get("/api/teams?name=t-pay&payroll.amount.startswith=" + amount))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("UNSUPPORTED_FILTER"));
        }
        mvc.perform(get("/api/teams/" + team + "?expand=payroll").with(BOSS))
                .andExpect(jsonPath("$.data.payroll.amount").value("9000"));
    }

    @Test
    void expandAndRelationLinksRespectTheTargetTenant() throws Exception {
        long doc = create("/api/documents", "{\"name\":\"secret-a\"}", null, "rel-a");
        long folder = create("/api/folders", "{\"name\":\"f\",\"documentId\":" + doc + "}", null, "rel-a");

        mvc.perform(get("/api/folders/" + folder + "?expand=document").header("X-Tenant-Id", "rel-a"))
                .andExpect(jsonPath("$.data.document.name").value("secret-a"));
        mvc.perform(get("/api/folders/" + folder + "?expand=document").header("X-Tenant-Id", "rel-b"))
                .andExpect(jsonPath("$.data.document").doesNotExist());
        mvc.perform(get("/api/folders/" + folder + "?expand=document"))
                .andExpect(jsonPath("$.data.document").doesNotExist());

        mvc.perform(get("/api/folders?name=f&document.name.startswith=secret").header("X-Tenant-Id", "rel-b"))
                .andExpect(jsonPath("$.meta.totalElements").value(0));

        mvc.perform(json(post("/api/attachments"), "{\"name\":\"x\",\"documentId\":" + doc + "}")
                        .header("X-Tenant-Id", "rel-b"))
                .andExpect(status().isBadRequest());
    }

    // ---- multi-tenant ----

    @Test
    void cachedRelationFilterNeverCrossesTenants() throws Exception {
        long doc = create("/api/documents", "{\"name\":\"linked-a\"}", null, "link-a");
        create("/api/folders", "{\"name\":\"g\",\"documentId\":" + doc + "}", null, "link-a");

        String query = "/api/folders?document.name=linked-a";
        mvc.perform(get(query).header("X-Tenant-Id", "link-a"))
                .andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get(query).header("X-Tenant-Id", "link-b"))
                .andExpect(jsonPath("$.meta.totalElements").value(0));
    }

    @Test
    void cacheNeverCrossesTenants() throws Exception {
        long id = create("/api/documents", "{\"name\":\"cached-a\"}", null, "cache-a");
        mvc.perform(get("/api/documents").header("X-Tenant-Id", "cache-a"))
                .andExpect(content().string(containsString("cached-a")));
        mvc.perform(get("/api/documents/" + id).header("X-Tenant-Id", "cache-a")).andExpect(status().isOk());

        mvc.perform(get("/api/documents").header("X-Tenant-Id", "cache-b"))
                .andExpect(content().string(not(containsString("cached-a"))));
        mvc.perform(get("/api/documents/" + id).header("X-Tenant-Id", "cache-b"))
                .andExpect(status().isNotFound());
    }

    @Test
    void sparseFieldsetDoesNotPoisonTheCache() throws Exception {
        create("/api/documents", "{\"name\":\"sparse\"}", null, "sparse-t");
        mvc.perform(get("/api/documents?fields=name").header("X-Tenant-Id", "sparse-t"));

        mvc.perform(get("/api/documents").header("X-Tenant-Id", "sparse-t"))
                .andExpect(jsonPath("$.data[0].tenantId").value("sparse-t"));
    }

    @Test
    void updateCannotMoveARecordToAnotherTenant() throws Exception {
        long id = create("/api/documents", "{\"name\":\"stay\"}", null, "move-a");

        mvc.perform(json(put("/api/documents/" + id), "{\"tenantId\":\"move-b\"}").header("X-Tenant-Id", "move-a"))
                .andExpect(jsonPath("$.data.tenantId").value("move-a"));
    }

    @Test
    void historyAndRestoreAreTenantScopedAndSoftDeleteIsAudited() throws Exception {
        long id = create("/api/documents", "{\"name\":\"audited\"}", null, "hist-a");
        mvc.perform(delete("/api/documents/" + id).header("X-Tenant-Id", "hist-a"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/documents/" + id + "/history").header("X-Tenant-Id", "hist-b"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/documents/" + id + "/restore").header("X-Tenant-Id", "hist-b"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/documents/" + id + "/restore").header("X-Tenant-Id", "hist-a"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/documents/" + id + "/history").header("X-Tenant-Id", "hist-a"))
                .andExpect(content().string(containsString("\"DELETE\"")))
                .andExpect(content().string(containsString("\"deletedAt\"")));
    }

    /** Otherwise the right to update would be the right to delete, without its approval nor its audit. */
    @Test
    void onlyADeleteSetsTheDeletionDate() throws Exception {
        long id = create("/api/documents", "{\"name\":\"kept\",\"deletedAt\":\"2024-01-01T00:00:00Z\"}", null, "date-a");
        mvc.perform(json(put("/api/documents/" + id), "{\"name\":\"kept too\",\"deletedAt\":\"2024-01-01T00:00:00Z\"}")
                .header("X-Tenant-Id", "date-a")).andExpect(status().isOk());

        mvc.perform(get("/api/documents/" + id).header("X-Tenant-Id", "date-a"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("kept too")));
    }

    @Test
    void recordLimitIsCountedPerTenant() throws Exception {
        create("/api/quotas", "{}", null, "quota-a");
        create("/api/quotas", "{}", null, "quota-b");

        mvc.perform(json(post("/api/quotas"), "{}").header("X-Tenant-Id", "quota-a"))
                .andExpect(status().isForbidden());
    }

    // ---- configuration ----

    @Test
    void pageSizeSettingsAreApplied() throws Exception {
        for (int i = 0; i < 4; i++) create("/api/accounts", "{\"login\":\"page\"}", null, null);

        mvc.perform(get("/api/accounts?login=page")).andExpect(jsonPath("$.meta.size").value(2));
        mvc.perform(get("/api/accounts?login=page&size=50")).andExpect(jsonPath("$.meta.size").value(3));
    }

    @Test
    void cacheTtlExpires() throws Exception {
        long id = create("/api/settings", "{\"name\":\"old\"}", null, null);
        mvc.perform(get("/api/settings/" + id)).andExpect(jsonPath("$.data.name").value("old"));
        jdbc.update("UPDATE setting SET name = 'new' WHERE id = ?", id);
        mvc.perform(get("/api/settings/" + id)).andExpect(jsonPath("$.data.name").value("old"));

        Thread.sleep(1200);

        mvc.perform(get("/api/settings/" + id)).andExpect(jsonPath("$.data.name").value("new"));
    }

    // ---- soft delete ----

    @Test
    void softDeletedRecordCannotBeUpdated() throws Exception {
        long id = create("/api/documents", "{\"name\":\"gone\"}", null, "del-a");
        mvc.perform(delete("/api/documents/" + id).header("X-Tenant-Id", "del-a"))
                .andExpect(status().isNoContent());

        mvc.perform(json(put("/api/documents/" + id), "{\"name\":\"edited\"}").header("X-Tenant-Id", "del-a"))
                .andExpect(status().isNotFound());
    }

    @Test
    void softDeletedRecordsFreeTheirSlotAndRestoreRespectsTheLimit() throws Exception {
        long first = create("/api/slots", "{\"name\":\"one\"}", null, null);
        mvc.perform(delete("/api/slots/" + first)).andExpect(status().isNoContent());

        create("/api/slots", "{\"name\":\"two\"}", null, null);
        mvc.perform(post("/api/slots/" + first + "/restore")).andExpect(status().isForbidden());
    }

    // ---- owner assignment ----

    @Test
    void onlyAdminsCanAssignAnotherOwner() throws Exception {
        String forBob = "{\"title\":\"planted\",\"ownerId\":\"bob\"}";
        mvc.perform(json(post("/api/notes"), forBob).with(ALICE)).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/notes/bulk"), "[" + forBob + "]").with(ALICE))
                .andExpect(jsonPath("$.meta.succeeded").value(0));

        long mine = create("/api/notes", "{\"title\":\"kept\",\"ownerId\":\"alice\"}", ALICE, null);
        mvc.perform(json(put("/api/notes/" + mine), "{\"ownerId\":\"bob\"}").with(ALICE))
                .andExpect(status().isForbidden());

        create("/api/notes", forBob, BOSS, null);
    }

    // ---- dashboard and health ----

    @Test
    void dashboardStaysClosedToNonAdminsWhateverTheAuthorityClass() throws Exception {
        // a lambda authority cannot be read by reflection on its own class
        var lambdaUser = user("eve").authorities((org.springframework.security.core.GrantedAuthority) () -> "ROLE_USER");

        mvc.perform(get("/api/dashboard/metrics.json").with(lambdaUser)).andExpect(status().isForbidden());
        mvc.perform(get("/api/dashboard/metrics.json").with(BOSS))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void healthEndpointsExistWhenEnabled() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk());
        mvc.perform(get("/ready")).andExpect(status().isOk());
    }

    // ---- idempotency ----

    private ResultActions keyed(String key, String payload, RequestPostProcessor who) throws Exception {
        return mvc.perform(json(post("/api/ledgers"), payload).header("Idempotency-Key", key).with(who));
    }

    private int rows(String memo) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ledger WHERE memo = ?", Integer.class, memo);
    }

    @Test
    void sameKeyRunsTheRequestOnce() throws Exception {
        String first = keyed("k-once", "{\"memo\":\"once\",\"amount\":1}", ALICE)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        keyed("k-once", "{\"memo\":\"once\",\"amount\":1}", ALICE)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replay", "true"))
                .andExpect(content().json(first));
        keyed("k-once", "{\"memo\":\"once\",\"amount\":2}", ALICE)
                .andExpect(status().isUnprocessableEntity());

        assertThat(rows("once")).isEqualTo(1);
    }

    @Test
    void anotherUserNeverReceivesAReplay() throws Exception {
        keyed("k-shared", "{\"memo\":\"shared\",\"amount\":1}", ALICE).andExpect(status().isCreated());

        keyed("k-shared", "{\"memo\":\"shared\",\"amount\":1}", BOB)
                .andExpect(header().doesNotExist("Idempotency-Replay"));

        assertThat(rows("shared")).isEqualTo(2);
    }

    @Test
    void failedRequestCanBeRetriedWithTheSameKey() throws Exception {
        keyed("k-retry", "{\"memo\":\"retry\",\"amount\":-1}", ALICE).andExpect(status().isBadRequest());

        keyed("k-retry", "{\"memo\":\"retry\",\"amount\":-1}", ALICE).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flash_idempotency_keys WHERE response_status = 0",
                Integer.class)).isZero();
    }

    @Test
    void concurrentDuplicateIsRefusedWhileTheFirstOneRuns() throws Exception {
        LedgerService.gate = new CountDownLatch(1);
        CompletableFuture<Integer> first = CompletableFuture.supplyAsync(() -> {
            try {
                return keyed("k-race", "{\"memo\":\"slow\",\"amount\":1}", ALICE)
                        .andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Thread.sleep(500);

        try {
            keyed("k-race", "{\"memo\":\"slow\",\"amount\":1}", ALICE).andExpect(status().isConflict());
        } finally {
            LedgerService.gate.countDown();
        }

        assertThat(first.get()).isEqualTo(201);
        assertThat(rows("slow")).isEqualTo(1);
    }

    @Test
    void requestBodyIsNotStoredInClear() throws Exception {
        mvc.perform(json(post("/api/accounts"), "{\"login\":\"dan\",\"password\":\"s3cret-value\"}")
                .header("Idempotency-Key", "k-clear")).andExpect(status().isCreated());

        assertThat(jdbc.queryForList("SELECT CAST(request_body AS VARCHAR) FROM flash_idempotency_keys", String.class))
                .noneMatch(stored -> stored != null && stored.contains("s3cret-value"));
    }

    @Test
    void cachedListsAreNotMixedUpWhenAFilterLooksLikeTwo() throws Exception {
        String created = mvc.perform(post("/api/settings").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"twin\"}")).andReturn().getResponse().getContentAsString();
        String id = created.replaceAll(".*\"id\":(\\d+).*", "$1");

        mvc.perform(get("/api/settings").param("name", "twin").param("id", id))
                .andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get("/api/settings").param("name", "twin, id=" + id))
                .andExpect(jsonPath("$.meta.totalElements").value(0));
    }
}
