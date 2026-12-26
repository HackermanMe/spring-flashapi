package com.example.relations;

import com.example.relations.ShopApp.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import support.WithMockMvc;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** The session is closed as soon as the records are read: lazy relations must be loaded before that. */
@SpringBootTest(classes = ShopApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:closed-view;DB_CLOSE_DELAY=-1",
        "spring.jpa.open-in-view=false",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "flashapi.relations.max-depth=2",
        "flashapi.mcp.enabled=true"
})
@WithMockMvc
class ExpandWithoutOpenInViewTest {

    private static final int ORDERS = 5;

    @Autowired MockMvc mvc;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory factory;
    @Autowired TransactionTemplate transaction;
    @Autowired JdbcTemplate jdbc;
    private Long order;
    private Long customer;
    private Long other;
    private Long basket;
    private Long parcel;

    /** As many customers as orders, so that one query per row shows. */
    @BeforeEach
    void aShop() {
        transaction.executeWithoutResult(status -> {
            for (String entity : List.of("Parcel", "ShopOrder", "Customer", "Region", "Label", "Invoice", "Contract",
                    "Wish", "Basket", "Person")) {
                em.createQuery("from " + entity, Object.class).getResultList().forEach(em::remove);
                em.flush();
            }
            Label vip = saved(new Label());
            vip.text = "vip";
            for (int i = ORDERS; i > 0; i--) {
                Region region = saved(new Region());
                region.name = "region " + i;
                Customer buyer = saved(new Customer());
                buyer.name = "customer " + i;
                buyer.rating = "bad payer";
                buyer.region = region;
                buyer.labels = Set.of(vip);
                buyer.orderCount = 1;
                Order bought = saved(new Order());
                bought.reference = "order " + i;
                bought.customer = buyer;
                bought.invoice = saved(new Invoice());
                bought.invoice.total = "99.90";
                bought.contract = saved(new Contract());
                bought.contract.terms = "acme only";
                bought.contract.tenantId = "acme";
                bought.wish = saved(new Wish());
                bought.wish.text = "for ann only";
                bought.wish.ownerId = "ann";
                Parcel sent = saved(new Parcel());
                sent.customer = buyer;
                other = customer;
                order = bought.id;
                customer = buyer.id;
                parcel = sent.id;
            }
            Person ann = new Person();
            ann.login = "ann";
            Basket mine = saved(new Basket());
            mine.owner = saved(ann);
            basket = mine.id;
        });
    }

    private <T> T saved(T entity) {
        em.persist(entity);
        return entity;
    }

    private String raw(MockHttpServletRequestBuilder request, int status) throws Exception {
        var response = mvc.perform(request.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return response.getContentAsString();
    }

    private JsonNode send(MockHttpServletRequestBuilder request, int status) throws Exception {
        return new ObjectMapper().readTree(raw(request, status));
    }

    private JsonNode read(String url) throws Exception {
        return send(get(url), 200).path("data");
    }

    private long queries(String url) throws Exception {
        Statistics statistics = factory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        read(url);
        return statistics.getPrepareStatementCount();
    }

    // --- what is asked for is there ---

    @Test
    void aListGivesTheRelatedRecord() throws Exception {
        JsonNode orders = read("/api/orders?expand=customer&sort=reference,asc");
        assertThat(orders).hasSize(ORDERS);
        for (int i = 0; i < ORDERS; i++) {
            assertThat(orders.get(i).at("/customer/name").asText()).isEqualTo("customer " + (i + 1));
        }
        assertThat(read("/api/orders?expand=customer&fields=reference,customer").get(0).path("reference").asText())
                .startsWith("order ");
    }

    @Test
    void oneRecordGivesItsRelations() throws Exception {
        assertThat(read("/api/orders/" + order + "?expand=customer").at("/customer/name").asText()).isEqualTo("customer 1");

        JsonNode buyer = read("/api/customers/" + customer + "?expand=orders,labels,region");
        assertThat(buyer.at("/orders/0/reference").asText()).isEqualTo("order 1");
        assertThat(buyer.at("/labels/0/text").asText()).isEqualTo("vip");
        assertThat(buyer.at("/region/name").asText()).isEqualTo("region 1");
    }

    @Test
    void aListGivesTheCollections() throws Exception {
        for (JsonNode buyer : read("/api/customers?expand=orders,labels")) {
            assertThat(buyer.path("orders")).hasSize(1);
            assertThat(buyer.at("/orders/0/reference").asText())
                    .isEqualTo(buyer.path("name").asText().replace("customer", "order"));
            assertThat(buyer.at("/labels/0/text").asText()).isEqualTo("vip");
        }
    }

    @Test
    void anAbsentRelationIsNull() throws Exception {
        long id = send(post("/api/orders").content("{\"reference\":\"alone\"}"), 201).at("/data/id").asLong();
        JsonNode alone = read("/api/orders/" + id + "?expand=customer");
        assertThat(alone.has("customer")).isTrue();
        assertThat(alone.path("customer").isNull()).isTrue();
    }

    /** Whatever max-depth says: only the relations of the records themselves can be asked for. */
    @Test
    void theRelationsOfARelatedRecordStayOut() throws Exception {
        JsonNode buyer = read("/api/orders/" + order + "?expand=customer,customer.region").path("customer");
        assertThat(buyer.has("name")).isTrue();
        assertThat(buyer.has("region") || buyer.has("orders") || buyer.has("labels")).isFalse();
    }

    // --- without one query per row ---

    @Test
    void aRelationIsOneQueryForThePage() throws Exception {
        long plain = queries("/api/orders?fields=reference");
        assertThat(queries("/api/orders?expand=customer")).isEqualTo(plain + 1);
        assertThat(queries("/api/customers?expand=orders")).isEqualTo(plain + 1);
        assertThat(queries("/api/customers?expand=orders,labels,region")).isEqualTo(plain + 3);
        assertThat(queries("/api/orders")).isEqualTo(plain);
    }

    // --- under the rules of the related entity ---

    @Test
    void whatTheReaderMayNotSeeStaysOut() throws Exception {
        String url = "/api/orders/" + order + "?expand=customer,invoice,contract,wish";
        String stranger = raw(get(url).with(user("bob")).header("X-Tenant-Id", "globex"), 200);
        assertThat(stranger).contains("customer 1")
                .doesNotContain("99.90", "acme only", "for ann only", "bad payer", "rating");
        assertThat(raw(get(url), 200)).doesNotContain("99.90", "acme only", "for ann only");

        String list = raw(get("/api/orders?expand=invoice,contract,wish").with(user("bob")).header("X-Tenant-Id", "globex"), 200);
        assertThat(list).doesNotContain("99.90", "acme only", "for ann only");

        assertThat(raw(get(url).with(user("ann").roles("ADMIN")).header("X-Tenant-Id", "acme"), 200))
                .contains("99.90", "acme only", "for ann only").doesNotContain("bad payer");
    }

    @Test
    void theOwnerCanBeALazyRelation() throws Exception {
        String url = "/api/baskets/" + basket;
        send(put(url).content("{\"name\":\"x\"}").with(user("bob")), 403);
        assertThat(send(put(url).content("{\"name\":\"x\"}").with(user("ann")), 200).at("/data/name").asText()).isEqualTo("x");
        assertThat(send(get(url + "?expand=owner").with(user("bob")), 200).at("/data/owner/login").asText()).isEqualTo("ann");
        raw(delete(url).with(user("ann")), 204);
    }

    // --- the other ways to the same records ---

    @Test
    void writesAnswerAndCountersFollow() throws Exception {
        long id = send(post("/api/orders").content("{\"reference\":\"new\",\"customerId\":" + customer + "}"), 201)
                .at("/data/id").asLong();
        assertThat(read("/api/customers/" + customer).path("orderCount").asInt()).isEqualTo(2);
        assertThat(read("/api/orders/" + id + "?expand=customer").at("/customer/orderCount").asInt()).isEqualTo(2);

        send(put("/api/orders/" + id).content("{\"customerId\":" + other + "}"), 200);
        assertThat(read("/api/customers/" + customer).path("orderCount").asInt()).isEqualTo(1);
        assertThat(read("/api/customers/" + other).path("orderCount").asInt()).isEqualTo(2);

        send(post("/api/orders/bulk").content("[{\"reference\":\"bulk\",\"customerId\":" + other + "}]"), 201);
        assertThat(read("/api/customers/" + other + "?expand=orders").path("orders")).hasSize(3);
        raw(delete("/api/orders/" + id), 204);
        assertThat(read("/api/customers/" + other).path("orderCount").asInt()).isEqualTo(2);
    }

    @Test
    void anExportGivesTheKeyOfTheRelation() throws Exception {
        assertThat(raw(get("/api/orders/export?format=csv&fields=reference,customerId"), 200))
                .contains("reference", "order 1", String.valueOf(customer), String.valueOf(other));
    }

    @Test
    void agentsReadAndWriteTheSameRecords() throws Exception {
        assertThat(tool("list_orders", "{\"filters\":{\"customer.id\":" + customer + "}}").at("/data/0/reference").asText())
                .isEqualTo("order 1");
        assertThat(tool("get_order", "{\"id\":" + order + "}").at("/data/reference").asText()).isEqualTo("order 1");
        String data = "\"data\":{\"reference\":\"agent\",\"customerId\":" + customer + "}";
        assertThat(tool("create_order", "{\"dry_run\":true," + data + "}").path("dry_run").asBoolean()).isTrue();
        assertThat(tool("create_order", "{" + data + "}").at("/data/reference").asText()).isEqualTo("agent");
        // the tools have no expand
        assertThat(tool("list_orders", "{\"expand\":\"customer\"}").toString()).contains("Unknown argument");
    }

    private JsonNode tool(String name, String arguments) throws Exception {
        return send(post("/api/mcp").header("Accept", "application/json, text/event-stream").content(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + name
                        + "\",\"arguments\":" + arguments + "}}"), 200).at("/result/structuredContent");
    }

    @Test
    void aServiceOfTheApplicationKeepsItsOwnTransactions() throws Exception {
        assertThat(read("/api/parcels/" + parcel + "?expand=customer").at("/customer/name").asText()).isEqualTo("customer 1");
        assertThat(jdbc.queryForObject("select views from parcel where id = ?", Integer.class, parcel)).isEqualTo(1);

        assertThat(read("/api/parcels?expand=customer").findValuesAsText("name")).hasSize(ORDERS);
        assertThat(queries("/api/parcels?expand=customer")).isEqualTo(queries("/api/parcels") + 1);
    }
}
