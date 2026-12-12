package com.example.hardening;

import io.github.hackermanme.flashapi.ratelimit.RateLimitStore;
import java.time.Duration;
import java.util.stream.LongStream;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.fppt.jedismock.RedisServer;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import jakarta.persistence.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two instances of the same application behind an imaginary load balancer. Set FLASHAPI_TEST_REDIS
 * to host:port to use a real Redis instead of the Java one.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class ReplicasTest {

    @Entity(name = "Meter")
    @FlashEntity(rateLimit = true, rateLimitRequests = 5, rateLimitWindow = 60)
    public static class Meter {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
    }

    @Entity(name = "Gauge")
    @FlashEntity(cache = true, tenantField = "tenantId", websocket = true)
    public static class Gauge {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
        String label;
        BigDecimal reading;
        Instant readAt;
        String tenantId;
    }

    abstract String[] configuration() throws Exception;

    ConfigurableApplicationContext a;
    ConfigurableApplicationContext b;

    @BeforeAll
    void startInstances() throws Exception {
        List<String> args = new ArrayList<>(List.of(configuration()));
        args.add("--server.port=0");
        args.add("--spring.application.name=" + UUID.randomUUID());
        args.add("--spring.datasource.url=jdbc:h2:mem:" + getClass().getSimpleName() + ";DB_CLOSE_DELAY=-1");
        args.add("--spring.jpa.hibernate.ddl-auto=update");
        args.add("--flashapi.idempotency.enabled=true");
        a = new SpringApplicationBuilder(ConsumerApp.class).run(args.toArray(String[]::new));
        b = new SpringApplicationBuilder(ConsumerApp.class).run(args.toArray(String[]::new));
    }

    @AfterAll
    void stopInstances() {
        if (a != null) a.close();
        if (b != null) b.close();
    }

    @Test
    void theLimitIsCountedOnce() throws Exception {
        for (int i = 0; i < 5; i++) {
            var accepted = send(i % 2 == 0 ? a : b, "GET", "/api/meters", null);
            assertThat(accepted.statusCode()).isEqualTo(200);
            assertThat(accepted.headers().firstValue("X-RateLimit-Remaining")).hasValue(String.valueOf(4 - i));
        }
        for (var instance : List.of(a, b)) {
            var refused = send(instance, "GET", "/api/meters", null);
            assertThat(refused.statusCode()).isEqualTo(429);
            assertThat(Integer.parseInt(refused.headers().firstValue("Retry-After").orElseThrow())).isBetween(1, 60);
        }
    }

    @Test
    void simultaneousRequestsAreAllCounted() throws Exception {
        var counts = new ArrayList<CompletableFuture<Long>>();
        for (int i = 0; i < 40; i++) {
            RateLimitStore store = (i % 2 == 0 ? a : b).getBean(RateLimitStore.class);
            counts.add(CompletableFuture.supplyAsync(() -> store.hit("busy", Duration.ofMinutes(1)).count()));
        }
        var seen = new ArrayList<Long>();
        for (var count : counts) seen.add(count.get(20, TimeUnit.SECONDS));
        assertThat(seen).containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, 40).boxed().toList());
    }

    @Test
    void aWindowThatEndsStartsAgain() throws Exception {
        RateLimitStore store = a.getBean(RateLimitStore.class);
        assertThat(store.hit("short", Duration.ofMillis(300)).count()).isEqualTo(1);
        var second = store.hit("short", Duration.ofMillis(300));
        assertThat(second.count()).isEqualTo(2);
        assertThat(second.resetIn()).isBetween(Duration.ofMillis(1), Duration.ofMillis(300));
        Thread.sleep(400);
        assertThat(store.hit("short", Duration.ofMillis(300)).count()).isEqualTo(1);
    }

    @Test
    void aRetrySentToAnotherInstanceIsNotExecutedAgain() throws Exception {
        String key = UUID.randomUUID().toString();
        var first = send(a, "POST", "/api/gauges", "{\"label\":\"once\"}", "Idempotency-Key", key, "X-Tenant-Id", "i");
        var retry = send(b, "POST", "/api/gauges", "{\"label\":\"once\"}", "Idempotency-Key", key, "X-Tenant-Id", "i");
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.headers().firstValue("Idempotency-Replay")).hasValue("true");
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(send(b, "POST", "/api/gauges", "{\"label\":\"other\"}", "Idempotency-Key", key, "X-Tenant-Id", "i")
                .statusCode()).isEqualTo(422);
    }

    @Test
    void simultaneousRetriesExecuteOnce() throws Exception {
        String key = UUID.randomUUID().toString();
        var calls = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int i = 0; i < 10; i++) {
            calls.add(client.sendAsync(request(i % 2 == 0 ? a : b, "POST", "/api/gauges", "{\"label\":\"race\"}",
                    "Idempotency-Key", key, "X-Tenant-Id", "race"), HttpResponse.BodyHandlers.ofString()));
        }
        for (var call : calls) assertThat(call.get(20, TimeUnit.SECONDS).statusCode()).isIn(201, 409);
        assertThat(database().queryForObject("SELECT COUNT(*) FROM gauge WHERE tenant_id='race'", Integer.class))
                .isEqualTo(1);
    }

    final HttpClient client = HttpClient.newHttpClient();

    JdbcTemplate database() {
        return a.getBean(JdbcTemplate.class);
    }

    private static int port(ConfigurableApplicationContext instance) {
        return Integer.parseInt(instance.getEnvironment().getProperty("local.server.port"));
    }

    static HttpRequest request(ConfigurableApplicationContext instance, String method, String path, String body,
                                       String... headers) {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port(instance) + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) request.headers(headers);
        return request.build();
    }

    HttpResponse<String> send(ConfigurableApplicationContext instance, String method, String path, String body,
                              String... headers) throws Exception {
        return client.send(request(instance, method, path, body, headers), HttpResponse.BodyHandlers.ofString());
    }

    static JsonNode json(HttpResponse<String> response) throws Exception {
        return new ObjectMapper().readTree(response.body());
    }

    static List<String> subscribe(ConfigurableApplicationContext instance, String tenant) throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.add("X-Tenant-Id", tenant);
        WebSocketSession session = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession s, TextMessage message) {
                received.add(message.getPayload());
            }
        }, headers, URI.create("ws://localhost:" + port(instance) + "/api/ws")).get(5, TimeUnit.SECONDS);
        session.sendMessage(new TextMessage("{\"action\":\"subscribe\",\"topic\":\"/topic/gauge\"}"));
        return received;
    }
}

/** Everything in Redis. */
class ReplicasWithRedisTest extends ReplicasTest {

    private RedisServer redis;

    @Override
    String[] configuration() throws Exception {
        String address = System.getenv("FLASHAPI_TEST_REDIS");
        if (address == null) {
            redis = RedisServer.newRedisServer().start();
            address = redis.getHost() + ":" + redis.getBindPort();
        }
        return new String[]{
                "--spring.data.redis.url=redis://" + address,
                "--spring.cache.type=redis",
                "--flashapi.rate-limit.store=redis",
                "--flashapi.idempotency.store=redis",
                "--flashapi.websocket.relay=redis"};
    }

    @AfterAll
    void stopRedis() throws Exception {
        if (redis != null) redis.stop();
    }

    @Test
    void aCacheEntryOfOneInstanceServesTheOthersUntilAnyOfThemWrites() throws Exception {
        String id = json(send(a, "POST", "/api/gauges",
                "{\"label\":\"old\",\"reading\":1.50,\"readAt\":\"2026-01-02T03:04:05Z\"}", "X-Tenant-Id", "t"))
                .at("/data/id").asText();
        String first = send(a, "GET", "/api/gauges/" + id, null, "X-Tenant-Id", "t").body();
        // behind the application's back: only a cached answer can still be the old one
        database().update("UPDATE gauge SET label='changed'");
        assertThat(send(b, "GET", "/api/gauges/" + id, null, "X-Tenant-Id", "t").body()).isEqualTo(first);
        assertThat(send(b, "GET", "/api/gauges/" + id, null, "X-Tenant-Id", "other").statusCode()).isEqualTo(404);

        send(b, "PUT", "/api/gauges/" + id, "{\"label\":\"new\"}", "X-Tenant-Id", "t");
        assertThat(json(send(a, "GET", "/api/gauges/" + id, null, "X-Tenant-Id", "t")).at("/data/label").asText())
                .isEqualTo("new");
    }

    @Test
    void eventsReachTheSubscribersOfEveryInstanceInsideTheirTenant() throws Exception {
        List<String> onA = subscribe(a, "acme");
        List<String> onB = subscribe(b, "acme");
        List<String> stranger = subscribe(b, "globex");
        Thread.sleep(500);

        send(a, "POST", "/api/gauges", "{\"label\":\"relayed\"}", "X-Tenant-Id", "acme");
        Thread.sleep(1500);

        assertThat(onA).singleElement().asString().contains("relayed", "ENTITY_CREATED");
        assertThat(onB).isEqualTo(onA);
        assertThat(stranger).isEmpty();
    }
}

/** Nothing but the database the application already has. */
class ReplicasWithDatabaseTest extends ReplicasTest {
    @Override
    String[] configuration() {
        return new String[]{"--flashapi.rate-limit.store=jdbc"};
    }
}

/** What scaling.md promises when Redis stops answering. */
class RedisOutageTest {

    @Test
    void theApplicationKeepsServing() throws Exception {
        RedisServer redis = RedisServer.newRedisServer().start();
        try (var app = new SpringApplicationBuilder(ConsumerApp.class).run("--server.port=0",
                "--spring.datasource.url=jdbc:h2:mem:outage;DB_CLOSE_DELAY=-1",
                "--spring.data.redis.url=redis://" + redis.getHost() + ":" + redis.getBindPort(),
                "--spring.data.redis.timeout=300ms", "--spring.cache.type=redis",
                "--flashapi.rate-limit.store=redis", "--flashapi.websocket.relay=redis",
                "--flashapi.idempotency.enabled=true", "--flashapi.idempotency.store=redis")) {
            assertThat(send(app, "GET", "/api/meters", null).statusCode()).isEqualTo(200);
            redis.stop();

            for (int i = 0; i < 7; i++) assertThat(send(app, "GET", "/api/meters", null).statusCode()).isEqualTo(200);
            assertThat(send(app, "POST", "/api/gauges", "{\"label\":\"plain\"}", "X-Tenant-Id", "o").statusCode())
                    .isEqualTo(201);
            assertThat(send(app, "GET", "/api/gauges", null, "X-Tenant-Id", "o").statusCode()).isEqualTo(200);

            var keyed = send(app, "POST", "/api/gauges", "{\"label\":\"keyed\"}", "X-Tenant-Id", "o",
                    "Idempotency-Key", "outage");
            assertThat(keyed.statusCode()).isEqualTo(500);
            assertThat(keyed.body()).contains("INTERNAL_ERROR").doesNotContain("edis");
            assertThat(app.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT COUNT(*) FROM gauge WHERE label='keyed'", Integer.class)).isZero();
        }
    }

    private static HttpResponse<String> send(ConfigurableApplicationContext app, String method, String path,
                                             String body, String... headers) throws Exception {
        return HttpClient.newHttpClient().send(ReplicasTest.request(app, method, path, body, headers),
                HttpResponse.BodyHandlers.ofString());
    }
}
