package com.example.hardening;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.hackermanme.flashapi.ratelimit.FlashRateLimiter;
import io.github.hackermanme.flashapi.websocket.FlashWebSocketHandler;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = ConsumerApp.class, properties = "spring.datasource.url=jdbc:h2:mem:lifecycle;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class LifecycleTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LinkedBlockingQueue<String> HOOKED = new LinkedBlockingQueue<>();

    @Autowired MockMvc mvc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired FlashRateLimiter rateLimiter;
    @Autowired FlashWebSocketHandler webSocket;

    @DynamicPropertySource
    static void webhookReceiver(DynamicPropertyRegistry registry) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            HOOKED.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
        registry.add("flashapi.webhook.urls", () -> url);
    }

    private ResultActions send(String path, String payload) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(payload));
    }

    private long create(String path, String payload) throws Exception {
        return JSON.readTree(send(path, payload).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).at("/data/id").asLong();
    }

    private int replies(long post) throws Exception {
        JsonNode body = JSON.readTree(mvc.perform(get("/api/posts/" + post))
                .andReturn().getResponse().getContentAsString());
        return body.at("/data/replies").asInt();
    }

    @Test
    void webhooksAreOnlySentForCommittedChanges() throws Exception {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            try {
                send("/api/signals", "{\"title\":\"rolled-back\"}").andExpect(status().isCreated());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            tx.setRollbackOnly();
        });
        assertThat(HOOKED.poll(1, TimeUnit.SECONDS)).isNull();

        String title = "a\u0001b \"quoted\"";
        create("/api/signals", JSON.writeValueAsString(Map.of("title", title)));

        String payload = HOOKED.poll(5, TimeUnit.SECONDS);
        assertThat(payload).isNotNull();
        assertThat(JSON.readTree(payload).at("/data/title").asText()).isEqualTo(title);
    }

    @Test
    void hooksOnProxiedBeansRunAndKeepTheirStatus() throws Exception {
        send("/api/gizmos", "{\"name\":\"reject\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("gizmo rejected"));
        send("/api/gizmos", "{\"name\":\"forbidden\"}").andExpect(status().isForbidden());
        send("/api/gizmos", "{\"name\":\"fine\"}").andExpect(status().isCreated());
    }

    @Test
    void hooksUsingTheServiceThatRunsThemAreNotForgotten() throws Exception {
        send("/api/gizmos", "{\"name\":\"circular\"}").andExpect(status().isBadRequest());
    }

    @Test
    void countersFollowRestoreAndReassignment() throws Exception {
        long first = create("/api/posts", "{\"title\":\"first\"}");
        long second = create("/api/posts", "{\"title\":\"second\"}");
        long reply = create("/api/replies", "{\"postId\":" + first + "}");
        assertThat(replies(first)).isEqualTo(1);

        mvc.perform(delete("/api/replies/" + reply)).andExpect(status().isNoContent());
        assertThat(replies(first)).isZero();

        mvc.perform(post("/api/replies/" + reply + "/restore")).andExpect(status().isNoContent());
        assertThat(replies(first)).isEqualTo(1);

        mvc.perform(put("/api/replies/" + reply).contentType(MediaType.APPLICATION_JSON)
                .content("{\"postId\":" + second + "}")).andExpect(status().isOk());
        assertThat(replies(first)).isZero();
        assertThat(replies(second)).isEqualTo(1);
    }

    @Test
    void eventsCarryingDatesAreDelivered() throws Exception {
        WebSocketSession session = Mockito.mock(WebSocketSession.class);
        Mockito.when(session.isOpen()).thenReturn(true);
        webSocket.handleMessage(session, new TextMessage("{\"action\":\"subscribe\",\"topic\":\"/topic/entities\"}"));

        webSocket.broadcast("CustomThing", "ENTITY_CREATED", Map.of("at", Instant.now()));

        Mockito.verify(session).sendMessage(Mockito.any());
    }

    @Test
    void pdfExportHandlesManyColumns() throws Exception {
        create("/api/wides", "{\"f01\":\"x\"}");

        String pdf = mvc.perform(get("/api/wides/export?format=pdf"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/pdf"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.ISO_8859_1);

        // 14 columns of 50 points and 40 of margins: a narrower page would cut columns off
        var box = java.util.regex.Pattern.compile("/MediaBox\\s*\\[\\s*0 0 (\\d+)").matcher(pdf);
        assertThat(box.find()).isTrue();
        assertThat(Integer.parseInt(box.group(1))).isGreaterThanOrEqualTo(740);
    }

    @Test
    void rateLimiterForgetsIdleClients() throws Exception {
        for (String ip : new String[]{"10.1.0.1", "10.1.0.2", "10.1.0.3"}) {
            mvc.perform(get("/api/throttleds").with(request -> {
                request.setRemoteAddr(ip);
                return request;
            })).andExpect(status().isOk());
        }
        Thread.sleep(2200);
        mvc.perform(get("/api/throttleds")).andExpect(status().isOk());

        assertThat((Map<?, ?>) ReflectionTestUtils.getField(rateLimiter, "buckets")).hasSize(1);
    }
}
