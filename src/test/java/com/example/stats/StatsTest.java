package com.example.stats;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.hackermanme.flashapi.service.FlashOperations;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import support.WithMockMvc;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Figures never tell more than the list, whatever the type they are about. */
@SpringBootTest(classes = StatsApp.class, properties = "spring.datasource.url=jdbc:h2:mem:stats;DB_CLOSE_DELAY=-1")
@WithMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StatsTest {

    @Autowired MockMvc mvc;
    @Autowired FlashOperations operations;
    private long shop;

    private JsonNode send(MockHttpServletRequestBuilder request, String tenant, int status) throws Exception {
        var response = mvc.perform(request.with(user("ann")).header("X-Tenant-ID", tenant)
                .contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return new ObjectMapper().readTree(response.getContentAsString());
    }

    private JsonNode sale(String tenant, String status, String total, int units, String moment, String more) throws Exception {
        return send(post("/api/sales").content(("{'status':'%s','total':%s,'units':%d,'weight':0.5,'margin':9,'pin':1,"
                + "'soldOn':'%s','paidAt':'%sT23:30:00','sentAt':'%sT12:00:00Z'%s}").formatted(status, total, units, moment,
                moment, moment, more).replace('\'', '"')), tenant, 201);
    }

    private String data(String query) throws Exception {
        return send(get("/api/sales/stats?" + query), "acme", 200).path("data").toString().replace('"', '\'');
    }

    @BeforeAll
    void sales() throws Exception {
        shop = send(post("/api/shops").content("{\"name\":\"North\"}"), "acme", 201).at("/data/id").asLong();
        sale("acme", "PAID", "10.25", 2_000_000_000, "2026-01-31", ",'shopId':" + shop);
        sale("acme", "PAID", "5.25", 2_000_000_000, "2026-02-01", "");
        sale("acme", "LATE", "100", 1, "2026-02-14", ",'shopId':" + shop);
        sale("globex", "LATE", "9999", 1, "2026-02-14", "");
    }

    @Test
    void sumsAreExactAndDoNotOverflow() throws Exception {
        assertThat(data("groupBy=status&metrics=sum:total,sum:units,sum:weight")).isEqualTo(
                "[{'group':'PAID','count':2,'sum':{'total':15.5,'units':4000000000,'weight':1.0}},"
                        + "{'group':'LATE','count':1,'sum':{'total':100.0,'units':1,'weight':0.5}}]");
    }

    @Test
    void datesAreCutWhateverTheirType() throws Exception {
        String byMonth = "[{'group':'2026-01','count':1},{'group':'2026-02','count':2}]";
        for (String date : List.of("soldOn", "paidAt", "sentAt")) {
            assertThat(data("groupBy=" + date + ":month")).as(date).isEqualTo(byMonth);
        }
        assertThat(data("groupBy=soldOn&size=2")).isEqualTo(
                "[{'group':'2026-02-01','count':1},{'group':'2026-02-14','count':1}]"); // the latest, in order
        assertThat(data("groupBy=paidAt:year&sort=group,asc")).isEqualTo("[{'group':'2026','count':3}]");
        assertThat(send(get("/api/sales/stats?groupBy=soldOn:hour"), "acme", 400).path("detail").asText())
                .contains("soldOn:year, soldOn:month, soldOn:day");
    }

    @Test
    void aRelationIsAGroup() throws Exception {
        assertThat(data("groupBy=shopId")).isEqualTo("[{'group':" + shop + ",'count':2},{'group':null,'count':1}]");
        assertThat(data("metrics=max:total&shop.name=North")).isEqualTo("[{'count':2,'max':{'total':100.0}}]");
    }

    @Test
    void whatIsNotShownIsNotSummedUpEither() throws Exception {
        for (String query : List.of("metrics=max:margin", "groupBy=margin", "metrics=min:pin", "groupBy=pin",
                "groupBy=terms", "metrics=sum:id")) {
            JsonNode refused = send(get("/api/sales/stats?" + query), "acme", 400);
            assertThat(refused.path("code").asText()).isEqualTo("INVALID_PARAMETER");
            assertThat(refused.path("detail").asText()).doesNotContain("margin").doesNotContain("pin");
        }
    }

    @Test
    void deletedRecordsAreCountedApartAndACreateIsSeenAtOnce() throws Exception {
        assertThat(send(get("/api/sales/stats"), "initech", 200).at("/meta/total").asInt()).isZero();
        long id = sale("initech", "PAID", "1", 1, "2026-01-01", "").at("/data/id").asLong();
        assertThat(send(get("/api/sales/stats"), "initech", 200).at("/meta/total").asInt()).isOne();
        mvc.perform(delete("/api/sales/" + id).with(user("ann")).header("X-Tenant-ID", "initech"));
        assertThat(send(get("/api/sales/stats"), "initech", 200).at("/meta/total").asInt()).isZero();
        assertThat(send(get("/api/sales/stats?deleted=true"), "initech", 200).at("/meta/total").asInt()).isOne();
    }

    @Test
    void theRulesOfTheListApply() throws Exception {
        assertThat(mvc.perform(get("/api/sales/stats").header("X-Tenant-ID", "acme"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        // the application replaced this list: its rules are not known here
        send(get("/api/passages/stats"), "acme", 400);
        JsonNode described = send(get("/api/describe"), "acme", 200).path("data");
        for (JsonNode entity : described) {
            assertThat(entity.path("operations").toString().contains("\"stats\""))
                    .isEqualTo(!entity.path("name").asText().equals("Passage"));
        }
        JsonNode paths = send(get("/api/docs/openapi.json"), "acme", 200).path("paths");
        assertThat(paths.has("/api/sales/stats")).isTrue();
        assertThat(paths.has("/api/passages/stats")).isFalse();
    }

    @Test
    void theCodeOfTheApplicationAsksTheSame() {
        assertThat(operations.stats(StatsApp.Shop.class, Map.of("groupBy", "name")).toString())
                .contains("{group=North, count=1}");
    }
}
