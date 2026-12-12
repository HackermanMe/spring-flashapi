package com.example.hardening;

import com.sun.net.httpserver.HttpServer;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.hooks.FlashBeforeCreate;
import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import jakarta.persistence.*;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {ConsumerApp.class, ObservabilityTest.Probes.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:observability;DB_CLOSE_DELAY=-1",
        "flashapi.webhook.secret=s3cret",
        "flashapi.webhook.max-retries=0"
})
@AutoConfigureMockMvc
class ObservabilityTest {

    private static final String HEADER = "X-Correlation-Id";

    @Entity(name = "Crate")
    @FlashEntity(webhook = true)
    public static class Crate {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
        String label;
    }

    record Received(Map<String, String> headers, byte[] body) {}

    private static final BlockingQueue<Received> WEBHOOKS = new LinkedBlockingQueue<>();
    private static final List<Map<String, String>> OBSERVED = new CopyOnWriteArrayList<>();
    private static final List<String> LOGGED_IDS = new CopyOnWriteArrayList<>();
    private static HttpServer server;

    @DynamicPropertySource
    static void receiver(DynamicPropertyRegistry registry) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            WEBHOOKS.add(new Received(exchange.getRequestHeaders().entrySet().stream()
                    .collect(Collectors.toMap(e -> e.getKey().toLowerCase(), e -> e.getValue().get(0))),
                    exchange.getRequestBody().readAllBytes()));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        registry.add("flashapi.webhook.urls[0]", () -> "http://localhost:" + server.getAddress().getPort() + "/");
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @TestConfiguration
    static class Probes {

        @Bean
        ObservationRegistry observationRegistry() {
            ObservationRegistry registry = ObservationRegistry.create();
            registry.observationConfig().observationHandler(new ObservationHandler<>() {
                @Override
                public void onStop(Observation.Context context) {
                    if (!context.getName().startsWith("flashapi.")) return;
                    Map<String, String> tags = context.getLowCardinalityKeyValues().stream()
                            .collect(Collectors.toMap(KeyValue::getKey, KeyValue::getValue));
                    tags.put("name", context.getName());
                    OBSERVED.add(tags);
                }

                @Override
                public boolean supportsContext(Observation.Context context) {
                    return true;
                }
            });
            return registry;
        }

        @Bean
        Object crateHook() {
            return new CrateHook();
        }
    }

    public static class CrateHook {
        @FlashBeforeCreate
        public void before(Object entity, HttpServletRequest request) {
            if (!(entity instanceof Crate crate)) return;
            LOGGED_IDS.add(String.valueOf(MDC.get("correlationId")));
            if ("refused".equals(crate.label)) throw new IllegalArgumentException("not this one");
            if ("broken".equals(crate.label)) throw new IllegalStateException("hook failure");
        }
    }

    @Autowired MockMvc mvc;

    @BeforeEach
    void forget() {
        WEBHOOKS.clear();
        OBSERVED.clear();
        LOGGED_IDS.clear();
    }

    @Test
    void theIdOfTheCallerFollowsTheRequestEverywhere() throws Exception {
        mvc.perform(post("/api/crates").contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"a\"}")
                .header(HEADER, "order-42.A")).andExpect(status().isCreated())
                .andExpect(header().string(HEADER, "order-42.A"));
        assertThat(LOGGED_IDS).containsExactly("order-42.A");
        assertThat(WEBHOOKS.poll(5, TimeUnit.SECONDS).headers()).containsEntry("x-correlation-id", "order-42.A");

        mvc.perform(get("/api/crates/999").header(HEADER, "order-43")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.correlationId").value("order-43"));
        assertThat(MDC.get("correlationId")).isNull();
    }

    @Test
    void anIdIsCreatedWhenTheCallerSendsNoneOrAnUnsafeOne() throws Exception {
        String uuid = "[0-9a-f]{8}-[0-9a-f-]{27}";
        mvc.perform(get("/api/crates")).andExpect(header().string(HEADER, matchesPattern(uuid)));
        for (String unsafe : List.of("a b", "x\nforged log line", "x".repeat(65))) {
            mvc.perform(get("/api/crates/999").header(HEADER, unsafe))
                    .andExpect(header().string(HEADER, matchesPattern(uuid)))
                    .andExpect(jsonPath("$.correlationId", matchesPattern(uuid)));
        }
    }

    @Test
    void aTraceIdTakesOver() throws Exception {
        MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        try {
            mvc.perform(get("/api/crates/999").header(HEADER, "order-44"))
                    .andExpect(header().string(HEADER, "4bf92f3577b34da6a3ce929d0e0e4736"))
                    .andExpect(jsonPath("$.correlationId").value("4bf92f3577b34da6a3ce929d0e0e4736"));
        } finally {
            MDC.remove("traceId");
        }
    }

    @Test
    void operationsAreMeasuredByEntityAndOutcome() throws Exception {
        mvc.perform(get("/api/crates")).andExpect(status().isOk());
        mvc.perform(get("/api/crates/999")).andExpect(status().isNotFound());
        mvc.perform(get("/api/crates/export?format=csv")).andExpect(status().isOk());
        mvc.perform(post("/api/crates").contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"broken\"}"))
                .andExpect(status().isInternalServerError());
        mvc.perform(post("/api/crates").contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"refused\"}"))
                .andExpect(status().isBadRequest());
        assertThat(OBSERVED).containsExactly(
                Map.of("name", "flashapi.operation", "entity", "Crate", "operation", "list", "outcome", "SUCCESS"),
                Map.of("name", "flashapi.operation", "entity", "Crate", "operation", "getById", "outcome", "NOT_FOUND"),
                Map.of("name", "flashapi.operation", "entity", "Crate", "operation", "export", "outcome", "SUCCESS"),
                Map.of("name", "flashapi.operation", "entity", "Crate", "operation", "create", "outcome", "INTERNAL_ERROR"),
                Map.of("name", "flashapi.operation", "entity", "Crate", "operation", "create", "outcome", "INVALID_REQUEST"));
    }

    @Test
    void webhooksAreSignedAndMeasured() throws Exception {
        mvc.perform(post("/api/crates").contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"é\"}"))
                .andExpect(status().isCreated());
        Received webhook = WEBHOOKS.poll(5, TimeUnit.SECONDS);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("s3cret".getBytes(), "HmacSHA256"));
        assertThat(webhook.headers()).containsEntry("x-flashapi-signature",
                "sha256=" + HexFormat.of().formatHex(mac.doFinal(webhook.body())));

        var sent = Map.of("name", "flashapi.webhook", "entity", "Crate", "event", "CREATE", "outcome", "SUCCESS");
        for (int i = 0; i < 50 && !OBSERVED.contains(sent); i++) Thread.sleep(100);
        assertThat(OBSERVED).contains(sent);
    }
}
