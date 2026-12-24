package com.example.hardening;

import io.github.hackermanme.flashapi.service.GenericCrudService;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FeatureSwitchesTest {

    private static List<String> routes(RequestMappingHandlerMapping mapping) {
        return mapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getMethodsCondition().getMethods().stream()
                        .flatMap(method -> info.getPatternValues().stream().map(path -> method + " " + path)))
                .toList();
    }

    @Nested
    @SpringBootTest(classes = ConsumerApp.class, properties = {
            "spring.datasource.url=jdbc:h2:mem:switches;DB_CLOSE_DELAY=-1",
            "flashapi.export.enabled=false",
            "flashapi.bulk.enabled=false",
            "flashapi.audit.enabled=false",
            "flashapi.rate-limit.enabled=false",
            "flashapi.cache.enabled=false",
            "flashapi.describe=false"
    })
    @WithMockMvc
    class EverythingOff {

        @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;
        @Autowired MockMvc mvc;

        @Test
        void routesOfDisabledFeaturesAreGone() throws Exception {
            assertThat(routes(mapping))
                    .contains("GET /api/notes", "POST /api/notes")
                    .noneMatch(r -> r.endsWith("/export") || r.endsWith("/bulk") || r.endsWith("/history")
                            || r.endsWith("/describe"));
            mvc.perform(get("/api/docs/openapi.json")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("/api/notes")))
                    .andExpect(content().string(not(containsString("/bulk"))))
                    .andExpect(content().string(not(containsString("/export"))));
        }

        @Test
        void rateLimitIsNotApplied() throws Exception {
            for (int i = 0; i < 4; i++) {
                mvc.perform(get("/api/discreets")).andExpect(status().isOk());
            }
        }
    }

    @Nested
    @SpringBootTest(classes = ConsumerApp.class, properties = {
            "spring.datasource.url=jdbc:h2:mem:nocrud;DB_CLOSE_DELAY=-1",
            "flashapi.crud.enabled=false"
    })
    class NoCrud {

        @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;

        @Test
        void noEntityIsExposed() {
            assertThat(routes(mapping)).noneMatch(r -> r.contains("/api/notes"));
        }
    }

    @Nested
    @SpringBootTest(classes = ConsumerApp.class,
            properties = "spring.datasource.url=jdbc:h2:mem:optout;DB_CLOSE_DELAY=-1")
    @WithMockMvc
    class PerEntity {

        @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;
        @Autowired MockMvc mvc;
        @Autowired GenericCrudService crudService;

        @Test
        void anEntityCanOptOut() throws Exception {
            assertThat(routes(mapping))
                    .contains("GET /api/discreets", "GET /api/notes/export", "GET /api/notes/{id}/history")
                    .noneMatch(r -> r.contains("/api/discreets/export") || r.contains("/api/discreets/bulk")
                            || r.contains("/api/discreets/{id}/history"));

            List<String> events = new CopyOnWriteArrayList<>();
            crudService.setEventBroadcaster((entity, type, data) -> events.add(entity));
            for (String path : List.of("/api/discreets", "/api/teams")) {
                mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                        .andExpect(status().isCreated());
            }
            assertThat(events).containsExactly("Team");
        }

        @Test
        void aReadOnlyEntityCannotBeRestored() {
            assertThat(routes(mapping)).contains("GET /api/archives").noneMatch(r -> r.startsWith("POST /api/archives"));
        }
    }
}
