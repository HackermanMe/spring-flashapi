package com.example.hardening;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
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

@SpringBootTest(classes = ConsumerApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:hardeningws;DB_CLOSE_DELAY=-1")
class WebSocketHardeningTest {

    private static final String BOSS = "Basic " + Base64.getEncoder().encodeToString("boss:pw".getBytes());

    @LocalServerPort
    private int port;

    private List<String> subscribe(WebSocketHttpHeaders headers) throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        WebSocketSession session = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession s, TextMessage message) {
                received.add(message.getPayload());
            }
        }, headers, URI.create("ws://localhost:" + port + "/api/ws")).get(5, TimeUnit.SECONDS);
        session.sendMessage(new TextMessage("{\"action\":\"subscribe\",\"topic\":\"/topic/entities\"}"));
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
    void foreignOriginIsRejected() {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("https://evil.example");

        assertThatThrownBy(() -> subscribe(headers)).hasMessageContaining("403");
    }
}
