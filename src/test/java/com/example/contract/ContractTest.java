package com.example.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import support.WithMockMvc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** The cases shared with the Python server and the TypeScript client. */
@SpringBootTest(classes = ContractApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:contract;DB_CLOSE_DELAY=-1",
        "flashapi.mcp.enabled=true", "flashapi.mcp.secret=a-secret-of-at-least-32-characters!"})
@WithMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired MockMvc mvc;
    private JsonNode cases;
    private final Map<String, Long> ids = new HashMap<>();

    @BeforeAll
    void load() throws Exception {
        cases = JSON.readTree(getClass().getResourceAsStream("/contract/cases.json"));
        for (JsonNode record : cases.path("records")) {
            JsonNode created = send(post("/api/gadgets").contentType(MediaType.APPLICATION_JSON).content(record.toString()), 201);
            ids.put(record.path("name").asText(), created.at("/data/id").asLong());
        }
    }

    private JsonNode send(MockHttpServletRequestBuilder request, int status) throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return JSON.readTree(response.getContentAsString());
    }

    private Stream<DynamicTest> each(String group, Check check) {
        return StreamSupport.stream(cases.path(group).spliterator(), false)
                .map(one -> dynamicTest(one.path("title").asText(), () -> check.on(one)));
    }

    private interface Check {
        void on(JsonNode one) throws Exception;
    }

    private static MockHttpServletRequestBuilder query(String path, JsonNode one) {
        MockHttpServletRequestBuilder request = get(path);
        one.path("query").fields().forEachRemaining(p -> request.queryParam(p.getKey(), p.getValue().asText()));
        return request;
    }

    @TestFactory
    Stream<DynamicTest> lists() {
        return each("lists", one -> {
            JsonNode answer = send(query("/api/gadgets", one), 200);
            List<String> names = new ArrayList<>();
            answer.path("data").forEach(record -> names.add(record.path("name").asText()));
            assertThat(JSON.<JsonNode>valueToTree(names)).isEqualTo(one.path("names"));
            assertThat(answer.at("/meta/totalElements").asInt()).isEqualTo(one.path("total").asInt());
        });
    }

    @TestFactory
    Stream<DynamicTest> refused() {
        return each("refused", one -> {
            String path = "/api/gadgets" + (one.has("id") ? "/" + one.path("id").asText() : "");
            assertThat(send(query(path, one), one.path("status").asInt()).path("code")).isEqualTo(one.path("code"));
        });
    }

    /** Servers may separate with a comma or a semicolon: the header tells which. */
    @TestFactory
    Stream<DynamicTest> exports() {
        return each("exports", one -> {
            String file = mvc.perform(query("/api/gadgets/export", one)).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8).substring(1);
            List<List<String>> rows = file.lines().map(line -> List.of(line.split("[,;]", -1))).toList();
            assertThat(JSON.<JsonNode>valueToTree(rows)).isEqualTo(one.path("rows"));
        });
    }

    @TestFactory
    Stream<DynamicTest> refusedExports() {
        return each("refusedExports", one ->
                assertThat(send(query("/api/gadgets/export", one), one.path("status").asInt()).path("code"))
                        .isEqualTo(one.path("code")));
    }

    @TestFactory
    Stream<DynamicTest> stats() {
        return each("stats", one -> {
            JsonNode answer = send(query("/api/gadgets/stats", one), 200);
            assertSame(answer.path("data"), one.path("data"));
            assertThat(answer.at("/meta/total").asInt()).isEqualTo(one.path("total").asInt());
            assertThat(answer.at("/meta/truncated")).isEqualTo(one.path("truncated"));
        });
    }

    @TestFactory
    Stream<DynamicTest> refusedStats() {
        return each("refusedStats", one ->
                assertThat(send(query("/api/gadgets/stats", one), one.path("status").asInt()).path("code"))
                        .isEqualTo(one.path("code")));
    }

    /** 20 and 20.0 are the same number. */
    private static void assertSame(JsonNode actual, JsonNode expected) {
        assertThat(actual.equals((a, b) -> a.isNumber() && b.isNumber() && a.asDouble() == b.asDouble() ? 0
                : a.equals(b) ? 0 : 1, expected)).as(actual + " should be " + expected).isTrue();
    }

    @TestFactory
    Stream<DynamicTest> tools() {
        return each("tools", one -> {
            String arguments = one.path("arguments").toString();
            for (var id : ids.entrySet()) arguments = arguments.replace("\"$" + id.getKey() + "\"", id.getValue().toString());
            JsonNode result = rpc("tools/call",
                    "{\"name\":" + one.path("name") + ",\"arguments\":" + arguments + "}");
            assertThat(result.path("isError")).as(result.toString()).isEqualTo(one.path("isError"));
            one.path("answer").fields().forEachRemaining(expected ->
                    assertThat(result.path("structuredContent").path(expected.getKey())).isEqualTo(expected.getValue()));
        });
    }

    private JsonNode rpc(String method, String params) throws Exception {
        return send(post("/api/mcp").contentType(MediaType.APPLICATION_JSON).content(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}"), 200).path("result");
    }

    @Test
    void historyStartsWithTheLatest() throws Exception {
        String record = "/api/gadgets/" + send(post("/api/gadgets").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Stool\"}"), 201).at("/data/id").asLong();
        send(put(record).contentType(MediaType.APPLICATION_JSON).content("{\"stock\":1}"), 200);
        List<String> actions = new ArrayList<>();
        send(get(record + "/history"), 200).path("data").forEach(entry -> actions.add(entry.path("action").asText()));
        mvc.perform(delete(record)).andReturn();
        assertThat(JSON.<JsonNode>valueToTree(actions)).isEqualTo(cases.path("historyAfterAnUpdate"));
    }

    @Test
    void namesOfTheTools() throws Exception {
        TreeSet<String> names = new TreeSet<>();
        rpc("tools/list", "{}").path("tools").forEach(tool -> names.add(tool.path("name").asText()));
        assertThat(JSON.<JsonNode>valueToTree(names)).isEqualTo(cases.path("toolNames"));
    }

    @Test
    void descriptionForTheInterfaces() throws Exception {
        JsonNode expected = cases.path("described");
        JsonNode entity = send(get("/api/describe"), 200).path("data").path(0);
        for (String name : List.of("path", "name", "key")) assertThat(entity.path(name)).isEqualTo(expected.path(name));
        for (int i = 0; i < expected.path("operations").size(); i++) {
            assertThat(entity.path("operations").path(i)).isEqualTo(expected.path("operations").path(i));
        }
        assertThat(entity.path("fields")).hasSameSizeAs(expected.path("fields"));
        for (int i = 0; i < expected.path("fields").size(); i++) {
            JsonNode field = entity.path("fields").path(i);
            expected.path("fields").path(i).fields().forEachRemaining(property ->
                    assertThat(field.path(property.getKey())).as(field.toString()).isEqualTo(property.getValue()));
        }
    }

    @Test
    void descriptionForTheGenerators() throws Exception {
        JsonNode document = send(get("/api/docs/openapi.json"), 200);
        JsonNode entity = document.path("x-flashapi").path("entities").path("gadgets");
        cases.path("entity").fields().forEachRemaining(expected ->
                assertThat(entity.path(expected.getKey())).isEqualTo(expected.getValue()));
        JsonNode schema = document.at("/components/schemas/Gadget");
        assertThat(schema.path("required")).hasSize(6);
        assertThat(document.path("components").path("schemas").has(entity.path("create").asText())).isTrue();
    }
}
