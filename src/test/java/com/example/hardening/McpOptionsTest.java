package com.example.hardening;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.hackermanme.flashapi.security.ApprovalPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import support.WithMockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Updates wait as well, and someone else confirms. */
@SpringBootTest(classes = {ConsumerApp.class, McpOptionsTest.FourEyes.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:mcpoptions;DB_CLOSE_DELAY=-1",
        "flashapi.mcp.enabled=true", "flashapi.mcp.secret=another-secret-of-32-characters-ok",
        "flashapi.mcp.approve=update", "flashapi.mcp.public-url=https://shop.example/api/",
        "flashapi.strict-filters=false"
})
@WithMockMvc
class McpOptionsTest {

    @TestConfiguration
    static class FourEyes {
        @Bean
        ApprovalPolicy anotherPerson() {
            return (user, requestedBy) -> !user.equals(requestedBy);
        }
    }

    private static final RequestPostProcessor ALICE = user("alice").roles("USER");
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");

    @Autowired MockMvc mvc;
    @Autowired io.github.hackermanme.flashapi.autoconfigure.FlashProperties properties;

    private JsonNode call(String tool, String arguments) throws Exception {
        String answer = mvc.perform(post("/api/mcp").contentType(MediaType.APPLICATION_JSON).with(ALICE)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                                + "\",\"arguments\":" + arguments + "}}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(answer).at("/result/structuredContent");
    }

    @Test
    void theApplicationMayShowTheQuestionItself() throws Exception {
        long id = call("create_note", "{\"data\":{\"title\":\"a\",\"ownerId\":\"alice\"}}").at("/data/id").asLong();
        try {
            for (String page : new String[] {"https://shop.example/approve?", "https://shop.example/?page=approve&"}) {
                properties.getMcp().setApprovalUrl(page.endsWith("?") ? page.substring(0, page.length() - 1) : "https://shop.example/?page=approve");
                assertThat(call("update_note", "{\"id\":" + id + ",\"data\":{\"title\":\"b\"}}").path("approval_url").asText())
                        .startsWith(page + "token=");
            }
        } finally {
            properties.getMcp().setApprovalUrl(null);
        }
    }

    @Test
    void someoneElseConfirmsAnUpdate() throws Exception {
        long id = call("create_note", "{\"data\":{\"title\":\"a\",\"ownerId\":\"alice\"}}").at("/data/id").asLong();
        JsonNode asked = call("update_note", "{\"id\":" + id + ",\"data\":{\"title\":\"b\"}}");
        String url = asked.path("approval_url").asText();
        assertThat(url).startsWith("https://shop.example/api/mcp/approvals?token=");
        assertThat(asked.at("/preview/changes/title/to").asText()).isEqualTo("b");
        assertThat(call("get_note", "{\"id\":" + id + "}").at("/data/title").asText()).isEqualTo("a");

        String body = "{\"token\":\"" + url.substring(url.indexOf('=') + 1) + "\"}";
        mvc.perform(post("/api/mcp/approvals").contentType(MediaType.APPLICATION_JSON).content(body).with(ALICE))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/mcp/approvals").contentType(MediaType.APPLICATION_JSON).content(body).with(BOSS))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.data.title").value("b"));
        // deletes are not on the list here
        assertThat(call("delete_note", "{\"id\":" + id + "}").path("deleted").asBoolean()).isTrue();
    }

    @Test
    void anAgentIsToldAboutAWrongFilterEvenWhenTheRoutesIgnoreIt() throws Exception {
        assertThat(call("list_settings", "{\"filters\":{\"nam\":\"x\"}}").path("code").asText()).isEqualTo("UNKNOWN_FILTER");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/settings?nam=x"))
                .andExpect(status().isOk());
    }
}
