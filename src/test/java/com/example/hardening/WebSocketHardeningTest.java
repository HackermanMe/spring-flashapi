package com.example.hardening;

import io.github.hackermanme.flashapi.service.FlashEventBroadcaster;
import io.github.hackermanme.flashapi.tenant.ScopeResolver;
import io.github.hackermanme.flashapi.tenant.Scopes;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = {ConsumerApp.class, WebSocketHardeningTest.Sites.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:hardeningws;DB_CLOSE_DELAY=-1")
class WebSocketHardeningTest {

    private static final List<String> EVENTS = new CopyOnWriteArrayList<>();

    @TestConfiguration
    static class Sites {
        @Bean
        FlashEventBroadcaster broken() {
            return (entity, type, data) -> {
                throw new IllegalStateException("down");
            };
        }

        @Bean
        FlashEventBroadcaster ownEvents() {
            return (entity, type, data) -> EVENTS.add(entity + " " + type);
        }

        @Bean
        ScopeResolver sites() {
            return request -> {
                String site = request.getHeader("X-Site");
                return site == null ? Scopes.none() : Scopes.of(site);
            };
        }
    }

    private static final String BOSS = "Basic " + Base64.getEncoder().encodeToString("boss:pw".getBytes());

    @LocalServerPort
    private int port;

    private List<String> subscribe(WebSocketHttpHeaders headers) throws Exception {
        return subscribe(headers, "/topic/entities");
    }

    private List<String> subscribe(WebSocketHttpHeaders headers, String... topics) throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        WebSocketSession session = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession s, TextMessage message) {
                received.add(message.getPayload());
            }
        }, headers, URI.create("ws://localhost:" + port + "/api/ws")).get(5, TimeUnit.SECONDS);
        for (String topic : topics) {
            session.sendMessage(new TextMessage("{\"action\":\"subscribe\",\"topic\":\"" + topic + "\"}"));
        }
        return received;
    }

    private void post(String path, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) request.headers(headers);
        assertThat(HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString())
                .statusCode()).isEqualTo(201);
    }

    @Test
    void securedEntitiesOnlyReachAllowedSubscribers() throws Exception {
        WebSocketHttpHeaders admin = new WebSocketHttpHeaders();
        admin.add("Authorization", BOSS);
        List<String> anonymous = subscribe(new WebSocketHttpHeaders());
        List<String> boss = subscribe(admin);
        Thread.sleep(300);

        post("/api/payrolls", "{\"amount\":\"9000\"}", "Authorization", BOSS);
        Thread.sleep(700);

        assertThat(boss).anyMatch(m -> m.contains("Payroll"));
        assertThat(anonymous).noneMatch(m -> m.contains("Payroll"));
    }

    @Test
    void anEventReachesTheTopicOfItsPathOnce() throws Exception {
        WebSocketHttpHeaders admin = new WebSocketHttpHeaders();
        admin.add("Authorization", BOSS);
        List<String> byPath = subscribe(admin, "/topic/payrolls");
        List<String> byBoth = subscribe(admin, "/topic/payrolls", "/topic/payroll", "/topic/entities");
        List<String> other = subscribe(admin, "/topic/documents");
        Thread.sleep(300);

        post("/api/payrolls", "{\"amount\":\"1234\"}", "Authorization", BOSS);
        Thread.sleep(700);

        assertThat(byPath).hasSize(1).first().asString().contains("\"path\":\"payrolls\"", "\"entity\":\"Payroll\"");
        assertThat(byBoth).hasSize(1);
        assertThat(other).isEmpty();
    }

    @Test
    void tenantEventsStayInsideTheirTenant() throws Exception {
        WebSocketHttpHeaders tenantA = new WebSocketHttpHeaders();
        tenantA.add("X-Tenant-Id", "ws-a");
        WebSocketHttpHeaders tenantB = new WebSocketHttpHeaders();
        tenantB.add("X-Tenant-Id", "ws-b");
        List<String> a = subscribe(tenantA);
        List<String> b = subscribe(tenantB);
        List<String> none = subscribe(new WebSocketHttpHeaders());
        Thread.sleep(300);

        post("/api/documents", "{\"name\":\"ws-doc\"}", "X-Tenant-Id", "ws-a");
        Thread.sleep(700);

        assertThat(a).anyMatch(m -> m.contains("ws-doc"));
        assertThat(b).noneMatch(m -> m.contains("ws-doc"));
        assertThat(none).noneMatch(m -> m.contains("ws-doc"));
    }

    @Test
    void scopedEventsStayInsideTheirScope() throws Exception {
        WebSocketHttpHeaders north = new WebSocketHttpHeaders();
        north.add("X-Site", "north");
        WebSocketHttpHeaders south = new WebSocketHttpHeaders();
        south.add("X-Site", "south");
        List<String> n = subscribe(north);
        List<String> s = subscribe(south);
        List<String> none = subscribe(new WebSocketHttpHeaders());
        Thread.sleep(300);

        post("/api/visits", "{\"label\":\"ws-visit\"}", "X-Site", "north");
        Thread.sleep(700);

        assertThat(n).anyMatch(m -> m.contains("ws-visit"));
        assertThat(s).noneMatch(m -> m.contains("ws-visit"));
        assertThat(none).noneMatch(m -> m.contains("ws-visit"));
    }

    @Test
    void eventsOfAnOwnedRecordOnlyReachItsOwnerAndTheAdmins() throws Exception {
        String login = "Basic " + Base64.getEncoder().encodeToString("alice:pw".getBytes());
        WebSocketHttpHeaders owner = new WebSocketHttpHeaders();
        owner.add("Authorization", login);
        WebSocketHttpHeaders other = new WebSocketHttpHeaders();
        other.add("Authorization", "Basic " + Base64.getEncoder().encodeToString("bob:pw".getBytes()));
        WebSocketHttpHeaders admin = new WebSocketHttpHeaders();
        admin.add("Authorization", BOSS);
        List<String> alice = subscribe(owner);
        List<String> bob = subscribe(other);
        List<String> boss = subscribe(admin);
        List<String> anonymous = subscribe(new WebSocketHttpHeaders());
        Thread.sleep(300);

        post("/api/diaries", "{\"title\":\"ws-diary\"}", "Authorization", login);
        Thread.sleep(700);

        assertThat(alice).anyMatch(m -> m.contains("ws-diary"));
        assertThat(boss).anyMatch(m -> m.contains("ws-diary"));
        assertThat(bob).noneMatch(m -> m.contains("ws-diary"));
        assertThat(anonymous).noneMatch(m -> m.contains("ws-diary"));
    }

    @Test
    void theBroadcastersOfTheApplicationHearAboutEventsToo() throws Exception {
        post("/api/visits", "{\"label\":\"heard\"}", "X-Site", "east");

        assertThat(EVENTS).contains("Visit ENTITY_CREATED");
    }

    @Test
    void simultaneousEventsAreAllDelivered() throws Exception {
        WebSocketHttpHeaders west = new WebSocketHttpHeaders();
        west.add("X-Site", "west");
        List<String> received = subscribe(west);
        Thread.sleep(300);

        try (var clients = java.util.concurrent.Executors.newFixedThreadPool(16)) {
            for (int i = 0; i < 200; i++) {
                clients.submit(() -> {
                    post("/api/visits", "{\"label\":\"crowd\"}", "X-Site", "west");
                    return null;
                });
            }
        }
        for (int i = 0; i < 50 && received.size() < 200; i++) Thread.sleep(100);

        assertThat(received).hasSize(200);
    }

    @Test
    void foreignOriginIsRejected() {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("https://evil.example");

        assertThatThrownBy(() -> subscribe(headers)).hasMessageContaining("403");
    }
}
