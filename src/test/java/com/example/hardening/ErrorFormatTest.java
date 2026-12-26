package com.example.hardening;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import jakarta.persistence.*;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.util.Locale;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Every error is an RFC 9457 problem, with a stable code and a text in the reader's language. */
@SpringBootTest(classes = {ConsumerApp.class, ErrorFormatTest.Messages.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:errors;DB_CLOSE_DELAY=-1",
        "flashapi.idempotency.enabled=true",
        "flashapi.bulk.max-items=3"
})
@WithMockMvc
class ErrorFormatTest {

    enum Size { SMALL, LARGE }

    @Entity(name = "Parcel")
    @FlashEntity(importable = true)
    public static class Parcel {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        @Column(unique = true)
        private String code;
        @NotBlank
        private String label;
        @Min(1)
        private Integer weight;
        private LocalDate sentOn;
        @Enumerated(EnumType.STRING)
        private Size size;
        @Version
        private long version;
    }

    @Entity(name = "Pallet")
    @FlashEntity(importable = true)
    public static class Pallet {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        @Column(nullable = false)
        private String origin;
        private String note;
        @ManyToOne(optional = false)
        private Parcel parcel;
    }

    @TestConfiguration
    static class Messages {

        @Bean
        StaticMessageSource messageSource() {
            StaticMessageSource messages = new StaticMessageSource();
            messages.addMessage("flashapi.error.AUTHENTICATION_REQUIRED", Locale.FRENCH, "Identifiez-vous");
            return messages;
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void empty() {
        jdbc.update("delete from pallet");
        jdbc.update("delete from parcel");
    }

    private ResultActions french(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(HttpHeaders.ACCEPT_LANGUAGE, "fr"));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void anErrorIsAProblemDetail() throws Exception {
        mvc.perform(get("/api/parcels/99")).andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.title").value("Not Found"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("Parcel not found"))
                .andExpect(jsonPath("$.instance").value("/api/parcels/99"))
                // what clients of earlier versions read
                .andExpect(jsonPath("$.error").value("Parcel not found"));
    }

    @Test
    void textsFollowTheReader() throws Exception {
        french(get("/api/parcels/99")).andExpect(jsonPath("$.detail").value("Parcel introuvable"))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(get("/api/parcels/99").header(HttpHeaders.ACCEPT_LANGUAGE, "de"))
                .andExpect(jsonPath("$.detail").value("Parcel not found"));
        // the application's own text wins
        french(get("/api/payrolls")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.detail").value("Identifiez-vous"));
    }

    @Test
    void refusedFieldsAreNamed() throws Exception {
        Locale server = Locale.getDefault();
        try {
            // the reader's language wins over the server's, whichever it is
            Locale.setDefault(Locale.ENGLISH);
            french(json(post("/api/parcels"), "{\"label\":\"\",\"weight\":0}")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.details[*].field", containsInAnyOrder("label", "weight")))
                    .andExpect(jsonPath("$.details[*].message", hasItem("ne doit pas être vide")));
            Locale.setDefault(Locale.FRENCH);
            mvc.perform(json(post("/api/parcels"), "{\"label\":\"\"}").header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                    .andExpect(jsonPath("$.details[*].message", hasItem("must not be blank")));
        } finally {
            Locale.setDefault(server);
        }

        mvc.perform(json(post("/api/parcels"), "{\"label\":\"a\",\"sentOn\":\"31/03/2026\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE"))
                .andExpect(jsonPath("$.details[0].field").value("sentOn"));
    }

    @Test
    void anUnreadableFilterIsTheClientsFault() throws Exception {
        mvc.perform(get("/api/parcels?sentOn.gte=yesterday")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE"))
                .andExpect(jsonPath("$.details[0].field").value("sentOn"));
        mvc.perform(get("/api/parcels?weight=heavy")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NUMBER"));
        mvc.perform(get("/api/parcels/abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NUMBER"));
        mvc.perform(get("/api/parcels?sort=secret")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_SORT"));
    }

    @Test
    void internalsAreNeverShown() throws Exception {
        mvc.perform(json(post("/api/parcels"), "[1]")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_BODY"))
                .andExpect(content().string(not(containsString("java."))));
        mvc.perform(json(post("/api/parcels"), "{\"label\":\"a\",\"size\":\"HUGE\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CHOICE"))
                .andExpect(jsonPath("$.detail", allOf(containsString("SMALL, LARGE"), not(containsString("example")))));
    }

    @Test
    void conflictsAreToldApart() throws Exception {
        mvc.perform(json(post("/api/parcels"), "{\"code\":\"A\",\"label\":\"a\"}")).andExpect(status().isCreated());
        french(json(post("/api/parcels"), "{\"code\":\"A\",\"label\":\"b\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_VALUE"))
                .andExpect(jsonPath("$.details[0].field").value("code"))
                .andExpect(jsonPath("$.detail").value("Cette valeur existe déjà"));
    }

    @Test
    void theFieldsTheDatabaseRefusesAreNamed() throws Exception {
        String saved = mvc.perform(json(post("/api/parcels"), "{\"label\":\"p\"}")).andReturn().getResponse().getContentAsString();
        String parcel = com.jayway.jsonpath.JsonPath.read(saved, "$.data.id").toString();
        french(json(post("/api/pallets"), "{}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[*].field", contains("origin", "parcelId")))
                .andExpect(jsonPath("$.details[0].message").value("Un champ obligatoire est vide"));
        mvc.perform(json(post("/api/pallets"), "{\"origin\":\"here\",\"note\":\"" + "x".repeat(300) + "\",\"parcelId\":" + parcel + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[*].field", contains("note")))
                .andExpect(jsonPath("$.details[0].message").value("At most 255 characters"));
        String created = mvc.perform(json(post("/api/pallets"), "{\"origin\":\"here\",\"parcelId\":" + parcel + "}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(created, "$.data.id").toString();
        mvc.perform(json(put("/api/pallets/" + id), "{\"origin\":null}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details[*].field", contains("origin")));
        // a duplicate and a missing relation keep their own codes, whatever the language of the database
        mvc.perform(json(post("/api/pallets"), "{\"origin\":\"here\",\"parcelId\":999999}"))
                .andExpect(jsonPath("$.code").value("REFERENCE_CONFLICT"));
        mvc.perform(multipart("/api/pallets/import").file(new org.springframework.mock.web.MockMultipartFile("file", "c.csv",
                        "text/csv", ("origin,parcelId\nhere," + parcel + "\n," + parcel + "\n").getBytes())))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errors[0].row").value(3))
                .andExpect(jsonPath("$.errors[0].column").value("origin"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_FAILED"));
    }

    @Test
    void bulkRequestsTellWhichItemFailed() throws Exception {
        french(json(post("/api/parcels/bulk"),
                "[{\"code\":\"A\",\"label\":\"a\"},{\"code\":\"A\",\"label\":\"b\"},{\"label\":\"\"}]"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.meta.failed").value(2))
                .andExpect(jsonPath("$.errors[*].index", contains(1, 2)))
                .andExpect(jsonPath("$.errors[*].code", contains("DUPLICATE_VALUE", "VALIDATION_FAILED")))
                .andExpect(jsonPath("$.errors[0].message").value("Cette valeur existe déjà"))
                .andExpect(jsonPath("$.errors[1].details[0].field").value("label"));
        mvc.perform(json(delete("/api/parcels/bulk"), "[999, \"abc\"]")).andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[*].code", contains("NOT_FOUND", "INVALID_NUMBER")));
        mvc.perform(json(post("/api/parcels/bulk"), "[{},{},{},{}]")).andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("TOO_MANY_ITEMS"));
        for (String body : new String[]{"[]", "{}", "[{},3]"}) {
            mvc.perform(json(post("/api/parcels/bulk"), body)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("LIST_EXPECTED"));
        }
    }

    @Test
    void textsAreNotFormattedTwice() throws Exception {
        mvc.perform(multipart("/api/parcels/import").file("file", "it's {0}\nA\n".getBytes()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", startsWith("Unknown column 'it's {0}'. Expected: code, label")));
    }

    @Test
    void theApiDocumentDescribesErrorsAndImports() throws Exception {
        mvc.perform(get("/api/docs/openapi.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/parcels'].get.responses.default['$ref']")
                        .value("#/components/responses/Problem"))
                .andExpect(jsonPath("$.components.responses.Problem.content['application/problem+json'].schema['$ref']")
                        .value("#/components/schemas/Problem"))
                .andExpect(jsonPath("$.components.schemas.Problem.properties.code.enum", hasItem("NOT_FOUND")))
                .andExpect(jsonPath("$.paths['/api/parcels/import'].post.requestBody.content['multipart/form-data']").exists())
                .andExpect(jsonPath("$.paths['/api/parcels/import/template'].get").exists())
                .andExpect(jsonPath("$.paths['/api/payrolls/import']").doesNotExist());
    }

    @Test
    void importReportsUseTheSameCodes() throws Exception {
        var file = new MockMultipartFile("file", "code,label,weight\nA,a,heavy\nB,,1\n".getBytes());
        mvc.perform(multipart("/api/parcels/import").file(file).header(HttpHeaders.ACCEPT_LANGUAGE, "fr"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errors[*].code", contains("INVALID_NUMBER", "VALIDATION_FAILED")))
                .andExpect(jsonPath("$.errors[0].message", startsWith("Un nombre est attendu")));
    }

    @Test
    void theInstanceIsThePathAsItWasSent() throws Exception {
        mvc.perform(get(java.net.URI.create("/api/parcels/a%20b")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.instance").value("/api/parcels/a%20b"));
    }

    @Test
    void aReusedIdempotencyKeyIsAProblemToo() throws Exception {
        mvc.perform(json(post("/api/parcels"), "{\"label\":\"a\"}").header("Idempotency-Key", "k1"))
                .andExpect(status().isCreated());
        french(json(post("/api/parcels"), "{\"label\":\"b\"}").header("Idempotency-Key", "k1"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.instance").value("/api/parcels"))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"))
                .andExpect(jsonPath("$.detail", containsString("autre requête")));
    }
}
