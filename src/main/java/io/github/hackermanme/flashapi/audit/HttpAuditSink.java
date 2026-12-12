package io.github.hackermanme.flashapi.audit;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Posts entries to a central audit service, as {@code {"source": "...", "entries": [...]}}. */
public final class HttpAuditSink implements AuditSink {

    private final URI url;
    private final String authorization;
    private final String source;
    private final Duration timeout;
    private final HttpClient client;
    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    /**
     * @param authorization value of the Authorization header, null for none
     * @param source        tells the receiver which application the ids belong to
     */
    public HttpAuditSink(String url, String authorization, String source, Duration timeout) {
        this.url = URI.create(url);
        this.authorization = authorization;
        this.source = source;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public void send(List<AuditEntry> entries) throws IOException, InterruptedException {
        byte[] body = mapper.writeValueAsBytes(Map.of("source", source, "entries", entries));
        HttpRequest.Builder request = HttpRequest.newBuilder(url).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (authorization != null) request.header("Authorization", authorization);
        int status = client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status < 200 || status >= 300) throw new IOException("The audit service answered " + status);
    }
}
