package com.example.hardening;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import support.WithMockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ConsumerApp.class, properties = "spring.datasource.url=jdbc:h2:mem:owned;DB_CLOSE_DELAY=-1")
@WithMockMvc
class OwnerReadsTest {

    private static final RequestPostProcessor ALICE = user("alice").roles("USER");
    private static final RequestPostProcessor BOB = user("bob").roles("USER");
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");

    @Autowired MockMvc mvc;

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private long create(String path, String body, RequestPostProcessor who) throws Exception {
        String response = mvc.perform(json(post(path), body).with(who))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return new ObjectMapper().readTree(response).at("/data/id").asLong();
    }

    @Test
    void eachUserOnlyReadsTheirOwn() throws Exception {
        long id = create("/api/diaries", "{\"title\":\"secret-a\"}", ALICE);
        String list = "/api/diaries?title=secret-a";

        // same query, other users: must not be served from the cache of the first
        mvc.perform(get(list).with(ALICE)).andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get(list).with(BOB)).andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get(list)).andExpect(status().isOk()).andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get(list).with(BOSS)).andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get("/api/diaries?search=secret").with(BOB)).andExpect(jsonPath("$.meta.totalElements").value(0));

        String one = "/api/diaries/" + id;
        mvc.perform(get(one).with(ALICE)).andExpect(status().isOk());
        mvc.perform(get(one).with(BOB)).andExpect(status().isNotFound());
        mvc.perform(get(one).with(BOSS)).andExpect(status().isOk());
        mvc.perform(get(one + "/history").with(ALICE)).andExpect(jsonPath("$.data.length()").value(1));
        mvc.perform(get(one + "/history").with(BOB)).andExpect(status().isNotFound());
        mvc.perform(get("/api/diaries/export?format=csv").with(BOB))
                .andExpect(content().string(not(containsString("secret-a"))));
        mvc.perform(get("/api/diaries/export?format=csv").with(ALICE))
                .andExpect(content().string(containsString("secret-a")));
    }

    @Test
    void theRecordsOfOthersDoNotExistForWritesEither() throws Exception {
        long id = create("/api/diaries", "{\"title\":\"kept\"}", ALICE);
        String one = "/api/diaries/" + id;

        mvc.perform(json(put(one), "{\"title\":\"x\"}").with(BOB)).andExpect(status().isNotFound());
        mvc.perform(delete(one).with(BOB)).andExpect(status().isNotFound());
        mvc.perform(json(delete("/api/diaries/bulk"), "[" + id + "]").with(BOB))
                .andExpect(jsonPath("$.meta.succeeded").value(0));
        mvc.perform(json(put(one), "{\"title\":\"kept 2\"}").with(ALICE)).andExpect(status().isOk());
        mvc.perform(delete(one).with(ALICE)).andExpect(status().isNoContent());
        mvc.perform(get("/api/diaries?deleted=true").with(BOB)).andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(post(one + "/restore").with(BOB)).andExpect(status().isNotFound());
        mvc.perform(post(one + "/restore").with(ALICE)).andExpect(status().isNoContent());
    }

    @Test
    void relationsDoNotLeadToTheRecordsOfOthers() throws Exception {
        long diary = create("/api/diaries", "{\"title\":\"rel-a\"}", ALICE);
        long page = create("/api/diaryPages", "{\"text\":\"p\",\"diaryId\":" + diary + "}", ALICE);

        mvc.perform(get("/api/diaryPages/" + page + "?expand=diary").with(ALICE))
                .andExpect(jsonPath("$.data.diary.title").value("rel-a"));
        mvc.perform(get("/api/diaryPages/" + page + "?expand=diary").with(BOB))
                .andExpect(content().string(not(containsString("rel-a"))));
        mvc.perform(get("/api/diaryPages?diary.title=rel-a").with(ALICE))
                .andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get("/api/diaryPages?diary.title=rel-a").with(BOB))
                .andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(json(post("/api/diaryPages"), "{\"text\":\"x\",\"diaryId\":" + diary + "}").with(BOB))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theOwnerCanBeARelation() throws Exception {
        create("/api/members", "{\"login\":\"alice\"}", BOSS);
        create("/api/letters", "{\"code\":\"P1\",\"receiverId\":\"alice\"}", ALICE);

        mvc.perform(get("/api/letters").with(ALICE)).andExpect(jsonPath("$.meta.totalElements").value(1));
        mvc.perform(get("/api/letters").with(BOB)).andExpect(jsonPath("$.meta.totalElements").value(0));
        mvc.perform(get("/api/letters/P1").with(ALICE)).andExpect(status().isOk());
        mvc.perform(get("/api/letters/P1").with(BOB)).andExpect(status().isNotFound());
        // no ownerAdminRoles: nobody else
        mvc.perform(get("/api/letters/P1").with(BOSS)).andExpect(status().isNotFound());
    }

    @Test
    void anUnknownFilterIsRefused() throws Exception {
        mvc.perform(get("/api/settings?nam=x")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_FILTER"))
                .andExpect(jsonPath("$.detail").value(containsString("id, name")))
                .andExpect(jsonPath("$.details[0].field").value("nam"));
        mvc.perform(get("/api/settings?name.like=x")).andExpect(jsonPath("$.code").value("UNKNOWN_FILTER"));
        mvc.perform(get("/api/settings/export?format=csv&nam=x")).andExpect(status().isBadRequest());
        // a hidden attribute is answered like one that does not exist
        mvc.perform(get("/api/accounts?apiToken=x")).andExpect(jsonPath("$.code").value("UNKNOWN_FILTER"))
                .andExpect(jsonPath("$.detail").value(not(containsString("apiToken"))));
        mvc.perform(get("/api/teams?account.apiToken=x")).andExpect(jsonPath("$.code").value("UNKNOWN_FILTER"));
        mvc.perform(get("/api/teams?payroll.amount=9000").with(ALICE))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FILTER"));
        mvc.perform(get("/api/teams?payroll.id=9000&search=x&deleted=false").with(ALICE)).andExpect(status().isOk());
    }
}
