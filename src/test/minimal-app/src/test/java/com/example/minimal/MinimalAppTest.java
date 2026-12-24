package com.example.minimal;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** Starts the application, or calls the one that -Dapp.url names: the native executable. */
class MinimalAppTest {

    private static String url = System.getProperty("app.url");
    private static ConfigurableApplicationContext app;

    @BeforeAll
    static void start() {
        if (url != null) return;
        app = SpringApplication.run(MinimalApp.class);
        url = "http://localhost:" + app.getEnvironment().getProperty("local.server.port");
    }

    @AfterAll
    static void stop() {
        if (app != null) app.close();
    }

    @Test
    void theApiWorksWithoutAnyOptionalDependency() throws Exception {
        assertThat(send("POST", "/api/authors", "{\"name\":\"Herbert\",\"biography\":\"Tacoma\"}").body()).contains("Herbert");
        String author = send("GET", "/api/authors", null).body().replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        var created = send("POST", "/api/books",
                "{\"title\":\"dune\",\"published\":\"1965-08-01\",\"authorId\":" + author + "}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).contains("1965-08-01").as("the hook ran").contains("Dune");
        String book = "/api/books/" + created.body().replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        assertThat(send("GET", "/api/books?title.contains=Du&expand=author", null).body()).contains("Dune", "Herbert");
        assertThat(send("GET", "/api/books/export?format=csv", null).body()).contains("Dune");
        assertThat(send("GET", "/api/docs/openapi.json", null).body()).contains("/api/books", "published");
        assertThat(send("GET", "/api/docs", null).body()).contains("swagger-ui");

        var updated = send("PUT", book, "{\"title\":\"dune II\"}");
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
        assertThat(send("GET", book, null).body()).as("the change is in the database").contains("Dune II");
        assertThat(send("GET", book + "/history", null).body()).contains("CREATE", "UPDATE", "Dune II");

        assertThat(send("POST", book + "/reprint", "{}").body()).isEqualTo("Dune II (reprint)");
        assertThat(send("GET", book, null).body()).contains("Dune II (reprint)");
        var unknown = send("POST", "/api/books/99999/reprint", "{}");
        assertThat(unknown.statusCode()).as(unknown.body()).isEqualTo(404);
        assertThat(unknown.body()).as("the error format of FlashAPI").contains("\"code\":\"NOT_FOUND\"");

        String loud = "/api/books/" + send("POST", "/api/books", "{\"title\":\"go!\"}").body()
                .replaceAll("(?s).*\"id\":(\\d+).*", "$1");
        send("PUT", loud, "{}");
        assertThat(send("GET", loud, null).body()).as("what only a hook changes is saved").contains("Go!!!");

        assertThat(send("POST", "/api/books/bulk", "[{\"title\":\"a\"},{\"title\":\"b\"}]").statusCode()).isEqualTo(201);

        var missing = send("GET", "/api/books/99999", null);
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.body()).contains("\"instance\":\"/api/books/99999\"", "\"code\":\"NOT_FOUND\"");

        var invalid = send("POST", "/api/books", "{\"published\":\"1965-08-01\"}");
        assertThat(invalid.statusCode()).as(invalid.body()).isBetween(400, 422);

        var orphan = send("POST", "/api/books", "{\"title\":\"x\",\"authorId\":99999}");
        assertThat(orphan.statusCode()).as(orphan.body()).isEqualTo(409);
        assertThat(orphan.body()).contains("REFERENCE_CONFLICT");

        assertThat(send("DELETE", book, null).statusCode()).isEqualTo(204);
        assertThat(send("GET", book, null).statusCode()).isEqualTo(404);

        assertThat(send("GET", "/api/authors/" + author, null).body()).contains("Herbert", "Tacoma");
        assertThat(send("DELETE", "/api/authors/" + author, null).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/authors/" + author, null).statusCode()).isEqualTo(404);
        assertThat(send("POST", "/api/authors/" + author + "/restore", null).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/authors/" + author, null).body()).contains("Herbert");
    }

    @Test
    void anAgentWorksWithoutAnyOptionalDependency() throws Exception {
        String author = "{\"name\":\"create_author\",\"arguments\":{\"data\":{\"name\":\"Le Guin\"}}}";
        assertThat(call(author)).contains("Le Guin", "\"isError\":false");
        String id = send("GET", "/api/authors?name=Le%20Guin", null).body().replaceAll("(?s).*\"id\":(\\d+).*", "$1");

        String asked = call("{\"name\":\"delete_author\",\"arguments\":{\"id\":" + id + "}}");
        assertThat(asked).contains("approval_required");
        String token = asked.replaceAll("(?s).*approvals\\?token=([^\"\\\\]+).*", "$1");
        assertThat(send("GET", "/api/mcp/approvals?token=" + token, null).body()).contains("delete_author");

        var approved = send("POST", "/api/mcp/approvals", "{\"token\":\"" + token + "\"}");
        assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
        assertThat(send("GET", "/api/authors/" + id, null).statusCode()).isEqualTo(404);
    }

    private String call(String params) throws Exception {
        return send("POST", "/api/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":" + params + "}").body();
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url + path))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", System.nanoTime() + method)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
