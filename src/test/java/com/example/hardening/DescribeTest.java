package com.example.hardening;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import support.WithMockMvc;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** An interface that builds itself is shown what its user may do, and nothing else. */
@SpringBootTest(classes = ConsumerApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:describe;DB_CLOSE_DELAY=-1", "flashapi.audit.enabled=true"
})
@WithMockMvc
class DescribeTest {

    private static final RequestPostProcessor ALICE = user("alice").roles("USER");
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");

    @Autowired MockMvc mvc;

    private JsonNode entities(RequestPostProcessor who) throws Exception {
        return new ObjectMapper().readTree(mvc.perform(get("/api/describe").with(who)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString()).path("data");
    }

    private static JsonNode named(JsonNode list, String property, String value) {
        for (JsonNode one : list) if (one.path(property).asText().equals(value)) return one;
        return null;
    }

    private static List<String> texts(JsonNode list) {
        List<String> all = new ArrayList<>();
        list.forEach(one -> all.add(one.asText()));
        return all;
    }

    @Test
    void anEntityIsOnlyDescribedToThoseWhoMayUseIt() throws Exception {
        assertThat(named(entities(ALICE), "name", "Payroll")).isNull();
        assertThat(texts(named(entities(BOSS), "name", "Payroll").path("operations")))
                .contains("list", "read", "create", "update", "delete");
        assertThat(texts(named(entities(ALICE), "name", "Note").path("operations"))).contains("restore", "history");
        assertThat(named(named(entities(ALICE), "name", "Note").path("fields"), "name", "deletedAt")
                .path("zoned").asBoolean()).isTrue();
    }

    @Test
    void hiddenFieldsStayHiddenAndWriteOnlyOnesAreOnlyWritten() throws Exception {
        JsonNode fields = named(entities(ALICE), "name", "Account").path("fields");
        JsonNode password = named(fields, "name", "password");
        assertThat(password.path("read").asBoolean()).isFalse();
        assertThat(password.path("create").asBoolean()).isTrue();
        assertThat(named(fields, "name", "apiToken")).isNull();
    }

    @Test
    void aRelationNamesItsTargetToThoseWhoMayListIt() throws Exception {
        JsonNode document = named(named(entities(ALICE), "name", "Attachment").path("fields"), "name", "documentId");
        assertThat(document.at("/relation/path").asText()).isEqualTo("documents");
        assertThat(document.at("/relation/expand").asText()).isEqualTo("document");
        assertThat(named(named(entities(ALICE), "name", "Team").path("fields"), "name", "payrollId").has("relation")).isFalse();
        assertThat(named(named(entities(BOSS), "name", "Team").path("fields"), "name", "payrollId").has("relation")).isTrue();
        // the tenant is given by the server
        assertThat(named(named(entities(ALICE), "name", "Attachment").path("fields"), "name", "tenantId")
                .path("create").asBoolean()).isFalse();
    }
}
