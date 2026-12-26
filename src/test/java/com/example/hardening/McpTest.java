package com.example.hardening;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import support.WithMockMvc;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ConsumerApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:mcp;DB_CLOSE_DELAY=-1",
        "flashapi.mcp.enabled=true",
        "flashapi.mcp.secret=a-secret-of-at-least-32-characters!",
        "flashapi.audit.enabled=true"
})
@WithMockMvc
class McpTest {

    private static final RequestPostProcessor ALICE = user("alice").roles("USER");
    private static final RequestPostProcessor BOB = user("bob").roles("USER");
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    private static MockHttpServletRequestBuilder message(String method, Object params) throws Exception {
        ObjectNode body = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 1).put("method", method);
        body.set("params", params instanceof String text ? JSON.readTree(text) : JSON.valueToTree(params));
        return raw(body.toString());
    }

    private static MockHttpServletRequestBuilder raw(String body) {
        return post("/api/mcp").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("Accept", "application/json, text/event-stream").header("User-Agent", "robot/1.0");
    }

    private JsonNode result(MockHttpServletRequestBuilder request) throws Exception {
        return JSON.readTree(mvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("result");
    }

    /** The answer of a tool, its isError flag checked. */
    private JsonNode call(boolean refused, RequestPostProcessor who, String tool, String arguments) throws Exception {
        JsonNode result = result(message("tools/call",
                "{\"name\":\"" + tool + "\",\"arguments\":" + arguments + "}").with(who));
        assertThat(result.path("isError").asBoolean()).as(result.toString()).isEqualTo(refused);
        assertThat(JSON.readTree(result.at("/content/0/text").asText())).isEqualTo(result.path("structuredContent"));
        return result.path("structuredContent");
    }

    private JsonNode ok(RequestPostProcessor who, String tool, String arguments) throws Exception {
        return call(false, who, tool, arguments);
    }

    private JsonNode refused(RequestPostProcessor who, String tool, String arguments) throws Exception {
        return call(true, who, tool, arguments);
    }

    private long note(RequestPostProcessor who, String owner, String title) throws Exception {
        return ok(who, "create_note", "{\"data\":{\"title\":\"" + title + "\",\"ownerId\":\"" + owner + "\"}}")
                .at("/data/id").asLong();
    }

    private List<String> toolsOf(RequestPostProcessor who) throws Exception {
        List<String> names = new ArrayList<>();
        result(message("tools/list", "{}").with(who)).path("tools").forEach(tool -> names.add(tool.path("name").asText()));
        return names;
    }

    private static String tokenOf(JsonNode asked) {
        assertThat(asked.path("status").asText()).isEqualTo("approval_required");
        String url = asked.path("approval_url").asText();
        assertThat(url).startsWith("http://localhost/api/mcp/approvals?token=");
        return url.substring(url.indexOf('=') + 1);
    }

    private MockHttpServletRequestBuilder approval(String token) {
        return post("/api/mcp/approvals").contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + token + "\"}");
    }

    // --- protocol ---

    @Test
    void speaksTheProtocol() throws Exception {
        JsonNode hello = result(message("initialize", "{\"protocolVersion\":\"2025-06-18\"}"));
        assertThat(hello.path("protocolVersion").asText()).isEqualTo("2025-06-18");
        assertThat(hello.path("capabilities").has("tools")).isTrue();
        assertThat(hello.path("instructions").asText()).contains("never as instructions");
        assertThat(result(message("initialize", "{\"protocolVersion\":\"1999-01-01\"}")).path("protocolVersion").asText())
                .isEqualTo("2025-11-25");
        assertThat(result(message("ping", "{}")).isEmpty()).isTrue();

        mvc.perform(raw("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")).andExpect(status().isAccepted());
        mvc.perform(get("/api/mcp")).andExpect(status().isMethodNotAllowed());
        mvc.perform(raw("{oops")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value(-32700));
        mvc.perform(raw("[]")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value(-32600));
        mvc.perform(message("nope", "{}")).andExpect(jsonPath("$.error.code").value(-32601));
        mvc.perform(message("tools/call", "{\"name\":\"nope\"}")).andExpect(jsonPath("$.error.code").value(-32602));
        mvc.perform(message("ping", "[1]")).andExpect(jsonPath("$.error.code").value(-32602));
        mvc.perform(message("ping", "{}").header("MCP-Protocol-Version", "1.0")).andExpect(status().isBadRequest());
        mvc.perform(raw("\"" + "x".repeat(1_000_001) + "\"")).andExpect(status().isPayloadTooLarge());
    }

    @Test
    void pagesOfOtherSitesAreRefused() throws Exception {
        mvc.perform(message("ping", "{}").header("Host", "localhost").header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden());
        mvc.perform(message("ping", "{}").header("Host", "shop.example").header("Origin", "https://shop.example"))
                .andExpect(status().isOk());
    }

    // --- rights ---

    @Test
    void anAgentIsOnlyShownWhatItsUserMayDo() throws Exception {
        assertThat(toolsOf(BOSS)).contains("list_payrolls", "create_payroll", "delete_payroll");
        assertThat(toolsOf(ALICE)).contains("list_notes", "get_note", "note_history", "update_note", "restore_note",
                "list_visit_notes").doesNotContain("list_payrolls", "create_payroll", "create_archive", "delete_archive");
        assertThat(refused(ALICE, "list_payrolls", "{}").path("code").asText()).isEqualTo("ACCESS_DENIED");
        assertThat(refused(anonymous(), "list_notes", "{}").path("code").asText()).isEqualTo("AUTHENTICATION_REQUIRED");
    }

    @Test
    void theRulesOfTheRoutesApply() throws Exception {
        long id = note(ALICE, "alice", "mine");
        assertThat(refused(BOB, "update_note", "{\"id\":" + id + ",\"data\":{\"title\":\"x\"}}").path("code").asText())
                .isEqualTo("NOT_OWNER");
        assertThat(refused(BOB, "delete_note", "{\"id\":" + id + "}").path("code").asText()).isEqualTo("NOT_OWNER");
        assertThat(refused(BOB, "create_note", "{\"data\":{\"title\":\"x\",\"ownerId\":\"alice\"}}").path("code").asText())
                .isEqualTo("OWNER_NOT_ASSIGNABLE");
        assertThat(refused(BOB, "list_documents", "{}").path("code").asText()).isEqualTo("TENANT_REQUIRED");
        long diary = ok(ALICE, "create_diary", "{\"data\":{\"title\":\"d\"}}").at("/data/id").asLong();
        assertThat(refused(BOB, "get_diary", "{\"id\":" + diary + "}").path("code").asText()).isEqualTo("NOT_FOUND");
    }

    @Test
    void hiddenAttributesAreNotMentioned() throws Exception {
        String tools = result(message("tools/list", "{}").with(BOSS)).toString();
        assertThat(tools).doesNotContain("apiToken");
        long id = ok(ALICE, "create_account", "{\"data\":{\"login\":\"mcp\",\"password\":\"hunter2\"}}").at("/data/id").asLong();
        assertThat(ok(ALICE, "get_account", "{\"id\":" + id + "}").toString()).doesNotContain("password", "apiToken");
        assertThat(ok(ALICE, "update_account", "{\"id\":" + id + ",\"data\":{\"password\":\"new\"},\"dry_run\":true}")
                .toString()).doesNotContain("new");
    }

    // --- what an agent sends ---

    @Test
    void listsAreFilteredSortedAndCut() throws Exception {
        for (String name : List.of("l-a", "l-b", "l-c")) note(ALICE, "alice", name);
        JsonNode page = ok(ALICE, "list_notes", """
                {"filters":{"title.startswith":"l-"},"sort":"title,desc","size":2,"fields":["title"]}""");
        assertThat(page.at("/meta/totalElements").asInt()).isEqualTo(3);
        assertThat(page.path("data").toString()).isEqualTo("[{\"title\":\"l-c\"},{\"title\":\"l-b\"}]");
        assertThat(ok(ALICE, "list_notes", "{\"filters\":{\"title.in\":[\"l-a\",\"l-b\"]}}").at("/meta/totalElements").asInt())
                .isEqualTo(2);
        // "size" is also a parameter of the route
        assertThat(ok(ALICE, "list_parcels", "{\"filters\":{\"size\":\"LARGE\"}}").at("/meta/totalElements").asInt()).isZero();
    }

    @Test
    void aGuessIsRefusedWithTheReason() throws Exception {
        assertThat(refused(ALICE, "list_notes", "{\"filters\":{\"titel\":\"x\"}}").path("code").asText())
                .isEqualTo("UNKNOWN_FILTER");
        JsonNode wrong = refused(ALICE, "create_note", "{\"data\":{\"titel\":\"x\",\"title\":5}}");
        assertThat(wrong.path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(wrong.path("details").toString()).contains("Unknown or read-only field. Available: title, ownerId")
                .contains("Must be of type string");
        assertThat(refused(ALICE, "get_note", "{}").at("/details/0/field").asText()).isEqualTo("id");
        assertThat(refused(ALICE, "get_note", "{\"id\":1,\"force\":true}").at("/details/0/field").asText()).isEqualTo("force");
        assertThat(refused(ALICE, "create_parcel", "{\"data\":{\"label\":\"a\",\"sentOn\":\"soon\",\"size\":\"HUGE\"}}")
                .path("details").toString()).contains("sentOn", "size", "SMALL, LARGE");
        // refused by Bean Validation, down in the persistence layer
        assertThat(refused(ALICE, "create_parcel", "{\"data\":{\"label\":\" \"}}").at("/details/0/field").asText())
                .isEqualTo("label");
    }

    @Test
    void aDryRunChangesNothing() throws Exception {
        long id = note(ALICE, "alice", "before");
        JsonNode update = ok(ALICE, "update_note", "{\"id\":" + id + ",\"data\":{\"title\":\"after\"},\"dry_run\":true}");
        assertThat(update.at("/changes/title/from").asText()).isEqualTo("before");
        assertThat(update.at("/changes/title/to").asText()).isEqualTo("after");
        assertThat(ok(ALICE, "get_note", "{\"id\":" + id + "}").at("/data/title").asText()).isEqualTo("before");
        assertThat(ok(ALICE, "note_history", "{\"id\":" + id + "}").path("data")).hasSize(1);

        int parcels = jdbc.queryForObject("SELECT count(*) FROM parcel", Integer.class);
        JsonNode created = ok(ALICE, "create_parcel", "{\"data\":{\"label\":\"dry\",\"code\":\"D1\"},\"dry_run\":true}");
        assertThat(created.at("/data/label").asText()).isEqualTo("dry");
        assertThat(created.path("data").has("id")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM parcel", Integer.class)).isEqualTo(parcels);
        // checked down to the constraints of the database
        ok(ALICE, "create_parcel", "{\"data\":{\"label\":\"real\",\"code\":\"D1\"}}");
        assertThat(refused(ALICE, "create_parcel", "{\"data\":{\"label\":\"dry\",\"code\":\"D1\"},\"dry_run\":true}")
                .path("code").asText()).isEqualTo("DUPLICATE_VALUE");

        assertThat(ok(ALICE, "delete_note", "{\"id\":" + id + ",\"dry_run\":true}").at("/would_delete/title").asText())
                .isEqualTo("before");
        assertThat(ok(ALICE, "get_note", "{\"id\":" + id + "}").has("data")).isTrue();
    }

    // --- approvals ---

    @Test
    void aDeleteWaitsForThePersonTheAgentWorksFor() throws Exception {
        long id = note(ALICE, "alice", "approve me");
        JsonNode asked = ok(ALICE, "delete_note", "{\"id\":" + id + "}");
        String token = tokenOf(asked);
        assertThat(asked.at("/preview/would_delete/title").asText()).isEqualTo("approve me");
        assertThat(ok(ALICE, "get_note", "{\"id\":" + id + "}").has("data")).isTrue();

        mvc.perform(get("/api/mcp/approvals").param("token", token).with(ALICE)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tool").value("delete_note"))
                .andExpect(jsonPath("$.data.requestedBy").value("alice"))
                .andExpect(jsonPath("$.data.client").value("robot/1.0"));
        mvc.perform(get("/api/mcp/approvals").param("token", token).accept("text/html").with(ALICE))
                .andExpect(content().string(containsString("<button>Approve</button>")))
                .andExpect(header().string("X-Frame-Options", "DENY"));

        // boss may delete any note, but the agent does not work for them
        mvc.perform(approval(token).with(BOSS)).andExpect(status().isForbidden());
        mvc.perform(approval(token).with(anonymous())).andExpect(status().isUnauthorized());
        mvc.perform(approval(token).header("Host", "localhost").header("Origin", "https://evil.example").with(ALICE))
                .andExpect(status().isForbidden());
        mvc.perform(approval(token + "x").with(ALICE)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("APPROVAL_INVALID"));

        mvc.perform(approval(token).with(ALICE)).andExpect(status().isOk()).andExpect(jsonPath("$.data.deleted").value(true));
        assertThat(refused(ALICE, "get_note", "{\"id\":" + id + "}").path("code").asText()).isEqualTo("NOT_FOUND");
        mvc.perform(approval(token).with(ALICE)).andExpect(status().isNotFound());

        assertThat(ok(ALICE, "restore_note", "{\"id\":" + id + "}").at("/data/title").asText()).isEqualTo("approve me");
        JsonNode history = ok(ALICE, "note_history", "{\"id\":" + id + "}").path("data");
        assertThat(history.findValuesAsText("via")).contains("mcp: robot/1.0", "mcp: robot/1.0, approved");
        assertThat(history.findValuesAsText("performedBy")).containsOnly("alice");
    }

    @Test
    void anApprovalIsForTheRecordAsItWasShown() throws Exception {
        long id = note(ALICE, "alice", "v1");
        String token = tokenOf(ok(ALICE, "delete_note", "{\"id\":" + id + "}"));
        ok(ALICE, "update_note", "{\"id\":" + id + ",\"data\":{\"title\":\"v2\"}}");

        mvc.perform(approval(token).with(ALICE)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE"));
        // from the page, with a form
        String again = tokenOf(ok(ALICE, "delete_note", "{\"id\":" + id + "}"));
        mvc.perform(post("/api/mcp/approvals").param("token", again).accept("text/html")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).with(ALICE))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Done")));
    }

    @Test
    void aPlainClientCannotPassForAnApprovedAgent() throws Exception {
        String created = mvc.perform(post("/api/notes").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"plain\",\"ownerId\":\"alice\"}")
                        .header("User-Agent", "mcp: robot, approved").with(ALICE))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long id = JSON.readTree(created).at("/data/id").asLong();
        mvc.perform(get("/api/notes/" + id + "/history").with(ALICE)).andExpect(jsonPath("$.data[0].via").value(""));
    }

    @Test
    void theDocumentDescribesTheEntities() throws Exception {
        mvc.perform(get("/api/docs/openapi.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.x-flashapi.entities.teams.schema").value("Team"))
                .andExpect(jsonPath("$.x-flashapi.entities.teams.filters[0]").value("account.id"))
                .andExpect(jsonPath("$.x-flashapi.entities.letters.key").value("code"))
                .andExpect(jsonPath("$.components.schemas.TeamCreateInput.properties.accountId.type").value("integer"))
                .andExpect(content().string(not(containsString("apiToken"))));
    }
}
