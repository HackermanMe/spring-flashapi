package com.example.hardening;

import io.github.hackermanme.flashapi.audit.FlashDataExportedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ConsumerApp.class, properties = "spring.datasource.url=jdbc:h2:mem:export;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@RecordApplicationEvents
class ExportPermissionTest {

    private static final RequestPostProcessor ALICE = user("alice").roles("USER");
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");

    @Autowired MockMvc mvc;
    @Autowired ApplicationEvents events;

    @Test
    void exportNeedsItsOwnPermission() throws Exception {
        mvc.perform(get("/api/statements").with(ALICE)).andExpect(status().isOk());
        mvc.perform(get("/api/statements/export?format=csv").with(ALICE)).andExpect(status().isForbidden());
        mvc.perform(get("/api/statements/export?format=csv")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/statements/export?format=csv").with(BOSS)).andExpect(status().isOk());
    }

    @Test
    void exportPermissionDoesNotReplaceReadPermission() throws Exception {
        mvc.perform(get("/api/margins/export?format=csv").with(ALICE)).andExpect(status().isForbidden());
    }

    @Test
    void everyExportIsReported() throws Exception {
        mvc.perform(post("/api/statements").with(BOSS)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"q4\"}"))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/statements/export?format=csv&title=q4").with(BOSS)).andExpect(status().isOk());
        mvc.perform(get("/api/statements/export?format=csv").with(ALICE)).andExpect(status().isForbidden());

        assertThat(events.stream(FlashDataExportedEvent.class)).singleElement().satisfies(event -> {
            assertThat(event.entity()).isEqualTo("Statement");
            assertThat(event.format()).isEqualTo("csv");
            assertThat(event.filters()).containsEntry("title", "q4");
            assertThat(event.rowCount()).isEqualTo(1);
            assertThat(event.actor()).isEqualTo("boss");
        });
    }
}
