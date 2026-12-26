package com.example.lists;

import com.example.lists.LibraryApp.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import support.WithMockMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** The session is closed as soon as a record is read or written: its lists must be loaded before that. */
@SpringBootTest(classes = LibraryApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:closed-lists;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=false",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "flashapi.webhook.max-retries=0",
        "flashapi.mcp.enabled=true",
        "flashapi.mcp.secret=a-secret-of-at-least-32-characters!"
})
@WithMockMvc
class ListsWithoutOpenInViewTest {

    private static final BlockingQueue<String> WEBHOOKS = new LinkedBlockingQueue<>();

    @Autowired MockMvc mvc;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory factory;
    @Autowired TransactionTemplate transaction;
    private Long book;
    private Long letter;
    private Long loan;
    private Long chart;

    @DynamicPropertySource
    static void listener(DynamicPropertyRegistry registry) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            WEBHOOKS.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        registry.add("flashapi.webhook.urls", () -> "http://localhost:" + server.getAddress().getPort());
    }

    @BeforeEach
    void aLibrary() {
        transaction.executeWithoutResult(status -> {
            for (String entity : List.of("Loan", "Book", "Letter", "Chart")) {
                em.createQuery("from " + entity, Object.class).getResultList().forEach(em::remove);
            }
            for (int i = 0; i < 5; i++) {
                Book read = new Book();
                read.title = "book";
                read.tags = List.of("old", "rare");
                read.names = Map.of("fr", "livre");
                em.persist(read);
                Letter sent = new Letter();
                sent.title = "letter";
                sent.tags = List.of("old", "rare");
                em.persist(sent);
                Loan lent = new Loan();
                lent.book = read;
                em.persist(lent);
                Chart drawn = new Chart();
                drawn.title = "chart";
                drawn.tags = List.of("old", "rare");
                em.persist(drawn);
                book = read.id;
                letter = sent.id;
                loan = lent.id;
                chart = drawn.id;
            }
        });
        WEBHOOKS.clear();
        LibraryApp.EVENTS.clear();
    }

    private String raw(MockHttpServletRequestBuilder request, int status) throws Exception {
        var response = mvc.perform(request.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return response.getContentAsString();
    }

    private JsonNode data(MockHttpServletRequestBuilder request, int status) throws Exception {
        return new ObjectMapper().readTree(raw(request, status)).path("data");
    }

    private long queries(String url) throws Exception {
        Statistics statistics = factory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        raw(get(url), 200);
        return statistics.getPrepareStatementCount();
    }

    private static void hasTags(JsonNode record) {
        assertThat(record.path("tags").toString()).isEqualTo("[\"old\",\"rare\"]");
    }

    /** What the others hear of the change, through a webhook and an event. */
    private static void announced(String change) throws Exception {
        String webhook = WEBHOOKS.poll(5, TimeUnit.SECONDS);
        assertThat(webhook).contains("\"" + change + "\"");
        hasTags(new ObjectMapper().readTree(webhook).path("data"));
        announcedAsEvent(change);
    }

    private static void announcedAsEvent(String change) {
        assertThat(LibraryApp.EVENTS).singleElement().asString()
                .contains("ENTITY_" + change + "D", "tags=[old, rare]");
    }

    @Test
    void readsGiveTheLists() throws Exception {
        JsonNode read = data(get("/api/books/" + book), 200);
        hasTags(read);
        assertThat(read.at("/names/fr").asText()).isEqualTo("livre");

        JsonNode books = data(get("/api/books"), 200);
        assertThat(books).hasSize(5);
        books.forEach(ListsWithoutOpenInViewTest::hasTags);
        hasTags(data(get("/api/books?fields=tags"), 200).get(0));
    }

    @Test
    void aListIsOneQueryForThePageAndNoneWhenNotAskedFor() throws Exception {
        long plain = queries("/api/books?fields=title");
        assertThat(queries("/api/books?fields=title,tags")).isEqualTo(plain + 1);
        assertThat(queries("/api/books")).isEqualTo(plain + 2);
    }

    @Test
    void aRelatedRecordGivesItsLists() throws Exception {
        hasTags(data(get("/api/loans/" + loan + "?expand=book"), 200).path("book"));
        for (JsonNode lent : data(get("/api/loans?expand=book"), 200)) hasTags(lent.path("book"));
    }

    @Test
    void anUpdateAnswersAndIsAnnounced() throws Exception {
        JsonNode updated = data(put("/api/books/" + book).content("{\"title\":\"new\"}"), 200);
        assertThat(updated.path("title").asText()).isEqualTo("new");
        hasTags(updated);
        announced("UPDATE");
    }

    @Test
    void theHistorySaysWhatWasInTheList() throws Exception {
        raw(put("/api/books/" + book).content("{\"tags\":[\"new\"]}"), 200);
        JsonNode change = data(get("/api/books/" + book + "/history"), 200).get(0).path("changes");
        assertThat(change).hasSize(1);
        assertThat(change.at("/tags/from").asText()).isEqualTo("[old, rare]");
        assertThat(change.at("/tags/to").asText()).isEqualTo("[new]");
    }

    @Test
    void aBulkUpdateAnswers() throws Exception {
        hasTags(data(put("/api/books/bulk").content("[{\"id\":" + book + ",\"title\":\"new\"}]"), 200).get(0));
        announced("UPDATE");
    }

    @Test
    void aCreateAnswersAndIsAnnounced() throws Exception {
        hasTags(data(post("/api/books").content("{\"title\":\"new\",\"tags\":[\"old\",\"rare\"]}"), 201));
        announced("CREATE");
    }

    @Test
    void aDeleteIsAnnouncedWithWhatIsGone() throws Exception {
        raw(delete("/api/loans/" + loan), 204);
        LibraryApp.EVENTS.clear();
        raw(delete("/api/books/" + book), 204);
        announced("DELETE");
    }

    @Test
    void aSoftDeleteAndARestoreAreAnnounced() throws Exception {
        raw(delete("/api/letters/" + letter), 204);
        announced("DELETE");
        LibraryApp.EVENTS.clear();
        raw(post("/api/letters/" + letter + "/restore"), 204);
        announcedAsEvent("RESTORE");
        hasTags(data(get("/api/letters/" + letter), 200));
    }

    @Test
    void anExportGivesTheLists() throws Exception {
        assertThat(raw(get("/api/books/export?format=csv"), 200)).contains("[old, rare]");
        assertThat(raw(get("/api/charts/export?format=csv"), 200)).contains("[old, rare]");
    }

    @Test
    void agentsReadTheLists() throws Exception {
        hasTags(tool("get_book", "{\"id\":" + book + "}").path("data"));
        hasTags(tool("list_books", "{}").at("/data/0"));
        JsonNode update = tool("update_book", "{\"id\":" + book + ",\"dry_run\":true,\"data\":{\"title\":\"new\"}}");
        assertThat(update.path("dry_run").asBoolean()).as(update.toString()).isTrue();
        assertThat(tool("delete_book", "{\"id\":" + book + "}").path("approval_url").asText()).isNotEmpty();
    }

    private JsonNode tool(String name, String arguments) throws Exception {
        String answer = raw(post("/api/mcp").header("Accept", "application/json, text/event-stream").content(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + name
                        + "\",\"arguments\":" + arguments + "}}"), 200);
        return new ObjectMapper().readTree(answer).at("/result/structuredContent");
    }

    @Test
    void aServiceOfTheApplicationGivesItsLists() throws Exception {
        hasTags(data(get("/api/charts/" + chart), 200));
        data(get("/api/charts"), 200).forEach(ListsWithoutOpenInViewTest::hasTags);
        hasTags(data(put("/api/charts/" + chart).content("{\"title\":\"new\"}"), 200));
        announced("UPDATE");
        LibraryApp.EVENTS.clear();
        raw(delete("/api/charts/" + chart), 204);
        announced("DELETE");
    }
}
