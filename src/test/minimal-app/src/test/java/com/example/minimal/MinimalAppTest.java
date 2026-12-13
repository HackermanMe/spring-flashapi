package com.example.minimal;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "flashapi.idempotency.enabled=true", "flashapi.multi-tenancy.enabled=false"})
class MinimalAppTest {

    @SpringBootApplication
    @EnableFlashApi
    static class App {
    }

    @Entity
    @FlashEntity(audit = true, webhook = true, cache = true, rateLimit = true)
    public static class Book {
        @Id
        @GeneratedValue
        private Long id;
        @Column(nullable = false)
        private String title;
        private LocalDate published;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public LocalDate getPublished() {
            return published;
        }

        public void setPublished(LocalDate published) {
            this.published = published;
        }
    }

    @Value("${local.server.port}")
    private int port;

    @Test
    void theApiWorksWithoutAnyOptionalDependency() throws Exception {
        var created = send("POST", "/api/books", "{\"title\":\"Dune\",\"published\":\"1965-08-01\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).contains("1965-08-01");

        assertThat(send("GET", "/api/books?title.contains=Du", null).body()).contains("Dune");
        assertThat(send("GET", "/api/books?format=csv", null).body()).contains("Dune");
        assertThat(send("GET", "/api/docs/openapi.json", null).body()).contains("/api/books");

        var missing = send("GET", "/api/books/99", null);
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.body()).contains("\"instance\":\"/api/books/99\"").contains("\"code\":\"NOT_FOUND\"");

        var invalid = send("POST", "/api/books", "{\"published\":\"1965-08-01\"}");
        assertThat(invalid.statusCode()).as(invalid.body()).isBetween(400, 422);
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", method + path + (body == null ? "" : body.hashCode()))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
