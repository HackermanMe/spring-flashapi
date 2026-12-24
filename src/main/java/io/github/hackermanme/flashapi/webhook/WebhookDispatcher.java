package io.github.hackermanme.flashapi.webhook;

import io.github.hackermanme.flashapi.registry.EntityFields;
import io.github.hackermanme.flashapi.json.Json;
import io.github.hackermanme.flashapi.observability.Correlation;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.SenderContext;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import io.github.hackermanme.flashapi.dashboard.MetricsCollector;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Dispatches webhook events asynchronously to configured URLs.
 * Uses a virtual thread executor for non-blocking I/O.
 * Retries failed deliveries up to the configured maximum.
 */
public final class WebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);

    private final ObjectMapper mapper = Json.MAPPER;
    private final List<String> urls;
    private final int maxRetries;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final ExecutorService executor;
    private final String secret;
    private final ObservationRegistry observations;
    private volatile MetricsCollector metricsCollector;

    public WebhookDispatcher(List<String> urls, int maxRetries, int timeoutSeconds) {
        this(urls, maxRetries, timeoutSeconds, null, ObservationRegistry.NOOP);
    }

    /** @param secret signs the requests, null to send them unsigned */
    public WebhookDispatcher(List<String> urls, int maxRetries, int timeoutSeconds, String secret,
                             ObservationRegistry observations) {
        this.secret = secret;
        this.observations = observations;
        this.urls = urls != null ? List.copyOf(urls) : List.of();
        this.maxRetries = maxRetries;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .build();
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    public void setMetricsCollector(MetricsCollector metricsCollector) {
        this.metricsCollector = metricsCollector;
    }

    public void dispatch(EntityMetadata meta, String event, Object entity) {
        if (urls.isEmpty()) return;
        if (!shouldFire(meta, event)) return;

        Map<String, Object> data = serializeEntity(meta, entity);
        String entityId = extractId(meta, entity);

        WebhookEvent payload = new WebhookEvent(
                event, meta.entityName(), entityId, data, Instant.now());

        String correlationId = Correlation.current();
        Observation origin = observations.getCurrentObservation();
        for (String url : urls) {
            executor.submit(() -> deliver(url, payload, correlationId, origin));
        }
    }

    private boolean shouldFire(EntityMetadata meta, String event) {
        if (!meta.webhookEnabled()) return false;
        return Arrays.asList(meta.webhookEvents()).contains(event);
    }

    private void deliver(String url, WebhookEvent payload, String correlationId, Observation origin) {
        final URI uri;
        final byte[] body;
        final String sig;
        try {
            uri = URI.create(url);
            body = mapper.writeValueAsBytes(payload);
            sig = secret != null ? "sha256=" + signature(body) : null;
        } catch (Exception e) {
            log.warn("Webhook error: {} {} → {}: {}",
                    payload.event(), payload.entity(), url, e.getMessage());
            if (metricsCollector != null) metricsCollector.recordWebhookFailed();
            return;
        }

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                HttpRequest.Builder request = HttpRequest.newBuilder()
                        .uri(uri)
                        .timeout(timeout)
                        .header("Content-Type", "application/json")
                        .header("X-FlashAPI-Event", payload.event())
                        .header("X-FlashAPI-Entity", payload.entity())
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body));
                if (sig != null) request.header("X-FlashAPI-Signature", sig);
                if (correlationId != null) request.header("X-Correlation-Id", correlationId);

                int status = send(request, payload, origin);
                if (isSuccess(status)) {
                    log.debug("Webhook delivered: {} {} → {} ({})",
                            payload.event(), payload.entity(), url, status);
                    if (metricsCollector != null) metricsCollector.recordWebhookSent();
                    return;
                }

                log.warn("Webhook failed: {} {} → {} (HTTP {}), attempt {}/{}",
                        payload.event(), payload.entity(), url, status,
                        attempt + 1, maxRetries + 1);
            } catch (Exception e) {
                log.warn("Webhook error: {} {} → {}, attempt {}/{}: {}",
                        payload.event(), payload.entity(), url,
                        attempt + 1, maxRetries + 1, e.getMessage());
            }

            if (attempt < maxRetries) {
                if (metricsCollector != null) metricsCollector.recordWebhookRetry();
                try {
                    Thread.sleep(Duration.ofSeconds((long) Math.pow(2, attempt)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        if (metricsCollector != null) metricsCollector.recordWebhookFailed();
    }

    /** One attempt, measured apart from the waiting between two of them. */
    private int send(HttpRequest.Builder request, WebhookEvent payload, Observation origin)
            throws IOException, InterruptedException {
        // a sender context lets tracing add its own headers to the request
        SenderContext<HttpRequest.Builder> context = new SenderContext<>(HttpRequest.Builder::setHeader);
        context.setCarrier(request);
        Observation observation = Observation.createNotStarted("flashapi.webhook", () -> context, observations)
                .contextualName(payload.entity() + " webhook")
                .lowCardinalityKeyValue("entity", payload.entity())
                .lowCardinalityKeyValue("event", payload.event())
                .parentObservation(origin)
                .start();
        String outcome = "ERROR";
        try {
            int status = httpClient.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            if (isSuccess(status)) outcome = "SUCCESS";
            return status;
        } catch (IOException | InterruptedException e) {
            observation.error(e);
            throw e;
        } finally {
            observation.lowCardinalityKeyValue("outcome", outcome).stop();
        }
    }

    private static boolean isSuccess(int status) {
        return status >= 200 && status < 300;
    }

    private String signature(byte[] body) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }

    private Map<String, Object> serializeEntity(EntityMetadata meta, Object entity) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (FieldMetadata field : meta.visibleFields()) {
            try {
                map.put(field.name(), EntityFields.read(field.javaField(), entity));
            } catch (IllegalAccessException e) {
                map.put(field.name(), null);
            }
        }
        return map;
    }

    private String extractId(EntityMetadata meta, Object entity) {
        try {
            Object id = EntityFields.read(meta.primaryKeyField().javaField(), entity);
            return id != null ? id.toString() : "null";
        } catch (IllegalAccessException e) {
            return "unknown";
        }
    }

}
