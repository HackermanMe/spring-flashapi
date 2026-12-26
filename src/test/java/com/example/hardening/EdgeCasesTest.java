package com.example.hardening;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import support.WithMockMvc;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {ConsumerApp.class, EdgeCasesTest.Application.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:edges;DB_CLOSE_DELAY=-1",
        "flashapi.dashboard.enabled=true"
})
@WithMockMvc
class EdgeCasesTest {

    @RestController
    static class OwnSignals {
        @RequestMapping("/api/signals")
        String any() { return "mine"; }
    }

    @TestConfiguration
    static class Application {
        @Bean OwnSignals ownSignals() { return new OwnSignals(); }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @TempDir Path directory;

    @Test
    void anEncodedIdentifierIsDecoded() throws Exception {
        jdbc.update("insert into shelf(label, width) values ('john@x.com été', 4)");

        mvc.perform(get(URI.create("/api/shelfs/john%40x.com%20%C3%A9t%C3%A9")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.width").value(4));
    }

    @Test
    void aMappingOfTheApplicationForAnyMethodIsKept() throws Exception {
        mvc.perform(get("/api/signals")).andExpect(content().string("mine"));
        mvc.perform(post("/api/signals").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(content().string("mine"));
    }

    @Test
    void expandingTwiceTheSameRelationIsNotAnError() throws Exception {
        mvc.perform(get("/api/shelfs?expand=post,post")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"width.contains=1", "width.startswith=1", "width.gt=abc", "id.in=1,x"})
    void aFilterThatDoesNotFitItsFieldIsABadRequest(String filter) throws Exception {
        mvc.perform(get("/api/shelfs?" + filter)).andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString("hibernate"))));
    }

    /** The "%" and "_" a user types are characters to find, not wildcards. */
    @ParameterizedTest
    @ValueSource(strings = {"search=0%_x!", "label.contains=0%_x!", "label.startswith=wild10%_", "label.endswith=%_x!"})
    void wildcardsInASearchAreTakenLiterally(String filter) throws Exception {
        jdbc.update("insert into shelf(label, width) values ('wild10%_x!', 71), ('wild100 yx!', 72)");
        try {
            mvc.perform(get("/api/shelfs").queryParam(filter.split("=")[0], filter.split("=")[1])
                            .queryParam("width.gte", "71").queryParam("width.lte", "72"))
                    .andExpect(jsonPath("$.meta.totalElements").value(1))
                    .andExpect(jsonPath("$.data[0].width").value(71));
        } finally {
            jdbc.update("delete from shelf where width in (71, 72)");
        }
    }

    /** 214748365 pages of 20 is just past the largest int: it used to show the first page again. */
    @Test
    void aPageTooFarIsEmpty() throws Exception {
        for (int i = 0; i < 10; i++) jdbc.update("insert into shelf(label, width) values ('far', 80)");
        mvc.perform(get("/api/shelfs?width=80&page=214748365&size=20")).andExpect(status().isOk())
                .andExpect(jsonPath("$.meta.totalElements").value(10))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void theDashboardPageKnowsItsOwnAddress() throws Exception {
        mvc.perform(get("/api/dashboard").with(user("boss").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"/api/dashboard/metrics.json\"")));
    }

    /** A few bytes must not keep the server busy for minutes. */
    @Test
    @Timeout(20)
    void aWorkbookWithAnImpossibleRowNumberIsRefused() throws Exception {
        byte[] template = mvc.perform(get("/api/shelfs/import/template?format=xlsx"))
                .andReturn().getResponse().getContentAsByteArray();
        mvc.perform(multipart("/api/shelfs/import").file(
                        new MockMultipartFile("file", withRow(template, "2147483000"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("FILE_UNREADABLE"));
    }

    private byte[] withRow(byte[] workbook, String number) throws Exception {
        var changed = new ByteArrayOutputStream();
        Path file = Files.write(directory.resolve("template.xlsx"), workbook);
        try (var in = new ZipFile(file.toFile()); var out = new ZipOutputStream(changed)) {
            for (ZipEntry entry : Collections.list(in.entries())) {
                byte[] content = in.getInputStream(entry).readAllBytes();
                if (entry.getName().endsWith("sheet1.xml")) {
                    content = new String(content, StandardCharsets.UTF_8)
                            .replace("</sheetData>", "<row r=\"" + number + "\"></row></sheetData>")
                            .getBytes(StandardCharsets.UTF_8);
                }
                out.putNextEntry(new ZipEntry(entry.getName()));
                out.write(content);
            }
        }
        return changed.toByteArray();
    }
}
