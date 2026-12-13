package com.example.hardening;

import com.jayway.jsonpath.JsonPath;
import io.github.hackermanme.flashapi.audit.FlashDataExportedEvent;
import io.github.hackermanme.flashapi.export.ExportColumn;
import io.github.hackermanme.flashapi.export.ExportDataset;
import io.github.hackermanme.flashapi.export.ExportJob;
import io.github.hackermanme.flashapi.export.ExportJobFinishedEvent;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {ConsumerApp.class, ExportJobTest.Reports.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:jobs;DB_CLOSE_DELAY=-1",
        "flashapi.tenant.trust-header=true",
        "flashapi.export.background.threshold=10",
        "flashapi.export.background.max-per-user=2"
})
@WithMockMvc
class ExportJobTest {

    @TempDir static Path directory;

    @DynamicPropertySource
    static void directory(DynamicPropertyRegistry registry) {
        registry.add("flashapi.export.background.directory", directory::toString);
    }

    static final BlockingQueue<ExportJobFinishedEvent> FINISHED = new LinkedBlockingQueue<>();
    static final BlockingQueue<FlashDataExportedEvent> EXPORTED = new LinkedBlockingQueue<>();
    static volatile CountDownLatch gate;

    @TestConfiguration
    static class Reports {

        @EventListener
        void finished(ExportJobFinishedEvent event) {
            FINISHED.add(event);
        }

        @EventListener
        void exported(FlashDataExportedEvent event) {
            EXPORTED.add(event);
        }

        /** Each row tells who is exporting, so the test sees what the worker thread knows. */
        @Bean
        ExportDataset<String> big() {
            return new ExportDataset<>() {
                @Override public String id() { return "big"; }
                @Override public String title() { return "Big"; }
                @Override public String permission() { return "permitAll"; }
                @Override public Set<String> filters() { return Set.of("rows", "fail"); }
                @Override public List<ExportColumn<String>> columns() { return List.of(ExportColumn.text("row", r -> r)); }
                @Override public long count(Map<String, String> filters) { return Long.parseLong(filters.get("rows")); }

                @Override
                public Stream<String> rows(Map<String, String> filters) {
                    var auth = SecurityContextHolder.getContext().getAuthentication();
                    String who = TenantContext.get() + " " + (auth == null ? "nobody" : auth.getName())
                            + " " + LocaleContextHolder.getLocale();
                    return IntStream.range(0, (int) count(filters)).mapToObj(i -> {
                        await();
                        if (i == 5 && filters.containsKey("fail")) throw new IllegalStateException("jdbc:secret");
                        return who;
                    });
                }
            };
        }

        private static void await() {
            try {
                gate.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Autowired MockMvc mvc;

    @BeforeEach
    void reset() {
        gate = new CountDownLatch(0);
        FINISHED.clear();
        EXPORTED.clear();
    }

    private static MockHttpServletRequestBuilder as(String name, String tenant, String url) {
        return get(url).header("X-Tenant-Id", tenant).with(user(name)).locale(Locale.FRENCH);
    }

    private String start(String name, String url) throws Exception {
        var response = mvc.perform(as(name, "acme", url)).andExpect(status().isAccepted())
                .andExpect(header().doesNotExist("Content-Disposition"))
                .andReturn().getResponse();
        String id = JsonPath.read(response.getContentAsString(), "$.id");
        assertThat(response.getHeader("Location")).endsWith("/api/exports/jobs/" + id);
        return "/api/exports/jobs/" + id;
    }

    private static ExportJob finished() throws Exception {
        ExportJobFinishedEvent event = FINISHED.poll(10, TimeUnit.SECONDS);
        assertThat(event).as("finished event").isNotNull();
        return event.job();
    }

    @Test
    void theJobsAreDocumented() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/docs/openapi.json"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/exports/jobs'].get").exists())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/exports/jobs/{id}'].get").exists())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/exports/jobs/{id}/file'].get").exists());
    }

    @Test
    void aLargeExportRunsInTheBackground() throws Exception {
        String job = start("alice", "/api/exports/big?format=csv&rows=11");
        assertThat(finished().status()).isEqualTo(ExportJob.Status.DONE);

        mvc.perform(as("alice", "acme", job)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.rows").value(11))
                .andExpect(jsonPath("$.file").value(containsString(job + "/file")));
        String file = mvc.perform(as("alice", "acme", job + "/file")).andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString("big_")))
                .andExpect(header().string("Content-Type", containsString("text/csv")))
                .andReturn().getResponse().getContentAsString();
        assertThat(file.lines().skip(1)).hasSize(11).containsOnly("acme alice fr");
        assertThat(EXPORTED.poll(1, TimeUnit.SECONDS)).satisfies(event -> {
            assertThat(event.actor()).isEqualTo("alice");
            assertThat(event.tenantId()).isEqualTo("acme");
            assertThat(event.rowCount()).isEqualTo(11);
        });
    }

    @Test
    void smallOrAnonymousExportsAreSentRightAway() throws Exception {
        mvc.perform(as("alice", "acme", "/api/exports/big?format=csv&rows=10")).andExpect(status().isOk());
        // nobody could be allowed to fetch the file later
        mvc.perform(get("/api/exports/big?format=csv&rows=11").header("X-Tenant-Id", "acme"))
                .andExpect(status().isOk());
    }

    @Test
    void onlyItsOwnerSeesAJob() throws Exception {
        String job = start("carol", "/api/exports/big?format=csv&rows=11");
        finished();

        for (String url : List.of(job, job + "/file")) {
            mvc.perform(as("bob", "acme", url)).andExpect(status().isNotFound());
            mvc.perform(as("carol", "globex", url)).andExpect(status().isNotFound());
            mvc.perform(get(url).header("X-Tenant-Id", "acme")).andExpect(status().isUnauthorized());
        }
        mvc.perform(as("carol", "acme", "/api/exports/jobs")).andExpect(jsonPath("$.data", hasSize(1)));
        mvc.perform(as("bob", "acme", "/api/exports/jobs")).andExpect(jsonPath("$.data", hasSize(0)));
        mvc.perform(as("carol", "acme", "/api/exports/jobs/..%2F..%2Fpom.xml")).andExpect(status().is4xxClientError());
    }

    @Test
    void aUserCannotRunTooManyJobs() throws Exception {
        gate = new CountDownLatch(1);
        String url = "/api/exports/big?format=csv&rows=11";
        String running = start("dave", url);
        start("dave", url);
        mvc.perform(as("dave", "acme", url)).andExpect(status().isTooManyRequests());
        mvc.perform(as("dave", "acme", running + "/file")).andExpect(status().isConflict());
        start("erin", url);

        gate.countDown();
        finished();
        finished();
        finished();
        start("dave", url);
        finished();
    }

    @Test
    void aFailureIsReportedWithoutItsDetails() throws Exception {
        String job = start("frank", "/api/exports/big?format=csv&rows=11&fail=1");
        assertThat(finished().status()).isEqualTo(ExportJob.Status.FAILED);

        String body = mvc.perform(as("frank", "acme", job)).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.file").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("secret");
        mvc.perform(as("frank", "acme", job + "/file")).andExpect(status().isConflict());
        assertThat(directory.toFile().list((dir, name) -> name.endsWith(".part"))).isEmpty();
    }
}
