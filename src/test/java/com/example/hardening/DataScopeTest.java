package com.example.hardening;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ConsumerApp.class, properties = "spring.datasource.url=jdbc:h2:mem:scope;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class DataScopeTest {

    @Autowired MockMvc mvc;

    private static RequestPostProcessor agent(Object scopes) {
        ClaimAccessor principal = () -> scopes == null ? Map.of("sub", "x") : Map.of("data_scopes", scopes);
        return authentication(new TestingAuthenticationToken(principal, "n/a", "ROLE_USER"));
    }

    private static final RequestPostProcessor NORTH = agent("north");
    private static final RequestPostProcessor SOUTH = agent(List.of("south"));
    private static final RequestPostProcessor BOTH = agent(List.of("north", "south"));
    private static final RequestPostProcessor HQ = agent("*");
    private static final RequestPostProcessor NOBODY = agent(null);

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private long create(String path, String body, RequestPostProcessor who) throws Exception {
        String response = mvc.perform(json(post(path), body).with(who))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(response).at("/data/id").asLong();
    }

    @Test
    void readsStopAtTheScope() throws Exception {
        long south = create("/api/visits", "{\"label\":\"read-s\",\"siteId\":\"south\"}", SOUTH);

        mvc.perform(get("/api/visits?label=read-s").with(SOUTH)).andExpect(jsonPath("$.meta.totalElements").value(1));
        // same query, other user: must not be served from the cache of the first
        mvc.perform(get("/api/visits?label=read-s").with(NORTH)).andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get("/api/visits?label=read-s").with(NOBODY)).andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get("/api/visits?label=read-s").with(HQ)).andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get("/api/visits/" + south).with(SOUTH)).andExpect(status().isOk());
        mvc.perform(get("/api/visits/" + south).with(NORTH)).andExpect(status().isNotFound());
        mvc.perform(get("/api/visits/" + south + "/history").with(NORTH)).andExpect(status().isNotFound());
        mvc.perform(get("/api/visits/export?format=csv").with(NORTH))
                .andExpect(content().string(not(containsString("read-s"))));
        mvc.perform(get("/api/visits/export?format=csv").with(SOUTH))
                .andExpect(content().string(containsString("read-s")));
    }

    @Test
    void writesStopAtTheScope() throws Exception {
        long south = create("/api/visits", "{\"label\":\"write-s\",\"siteId\":\"south\"}", SOUTH);

        mvc.perform(json(post("/api/visits"), "{\"label\":\"x\",\"siteId\":\"south\"}").with(NORTH))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("siteId")));
        // one allowed scope: filled in; several: the client has to say which
        mvc.perform(json(post("/api/visits"), "{\"label\":\"mine\"}").with(NORTH))
                .andExpect(jsonPath("$.data.siteId").value("north"));
        mvc.perform(json(post("/api/visits"), "{\"label\":\"x\"}").with(BOTH)).andExpect(status().isForbidden());

        mvc.perform(json(put("/api/visits/" + south), "{\"label\":\"taken\"}").with(NORTH))
                .andExpect(status().isNotFound());
        mvc.perform(json(put("/api/visits/" + south), "{\"siteId\":\"north\"}").with(SOUTH))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/visits/" + south).with(NORTH)).andExpect(status().isNotFound());
        mvc.perform(json(delete("/api/visits/bulk"), "[" + south + "]").with(NORTH))
                .andExpect(jsonPath("$.meta.succeeded").value(0));
        mvc.perform(get("/api/visits/" + south).with(SOUTH)).andExpect(jsonPath("$.data.label").value("write-s"));

        mvc.perform(delete("/api/visits/" + south).with(SOUTH)).andExpect(status().isNoContent());
        mvc.perform(post("/api/visits/" + south + "/restore").with(NORTH)).andExpect(status().isNotFound());
    }

    @Test
    void relationsDoNotLeadOutOfTheScope() throws Exception {
        long south = create("/api/visits", "{\"label\":\"rel-s\",\"siteId\":\"south\"}", SOUTH);
        long note = create("/api/visitNotes", "{\"text\":\"n\",\"visitId\":" + south + "}", SOUTH);

        mvc.perform(get("/api/visitNotes/" + note + "?expand=visit").with(SOUTH))
                .andExpect(jsonPath("$.data.visit.label").value("rel-s"));
        mvc.perform(get("/api/visitNotes/" + note + "?expand=visit").with(NORTH))
                .andExpect(content().string(not(containsString("rel-s"))));
        mvc.perform(get("/api/visitNotes?visit.label=rel-s").with(SOUTH))
                .andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get("/api/visitNotes?visit.label=rel-s").with(NORTH))
                .andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(json(post("/api/visitNotes"), "{\"text\":\"x\",\"visitId\":" + south + "}").with(NORTH))
                .andExpect(status().isBadRequest());
    }
}
