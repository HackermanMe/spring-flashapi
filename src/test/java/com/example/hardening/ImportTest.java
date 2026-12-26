package com.example.hardening;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashReadOnly;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.audit.FlashDataImportedEvent;
import io.github.hackermanme.flashapi.dataimport.ImportColumn;
import io.github.hackermanme.flashapi.dataimport.ImportDataset;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {ConsumerApp.class, ImportTest.Datasets.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:imports;DB_CLOSE_DELAY=-1",
        "flashapi.import.max-rows=20"
})
@WithMockMvc
class ImportTest {

    enum Status { ACTIVE, CLOSED }

    @Entity(name = "Article")
    @FlashEntity(importable = true)
    @FlashSecured(read = "authenticated", create = "ADMIN")
    public static class Article {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        @Column(unique = true)
        private String code;
        @NotBlank
        private String label;
        private BigDecimal price;
        private int quantity;
        private LocalDate soldOn;
        private LocalDateTime seenAt;
        private Boolean visible;
        @Enumerated(EnumType.STRING)
        private Status status;
        @FlashReadOnly
        private Instant checkedAt;
        @ManyToOne(fetch = FetchType.LAZY)
        private Fixtures.Team team;
    }

    private static final String HEADER = "code,label,price,quantity,soldOn,seenAt,visible,status,teamId";
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");
    private static final List<FlashDataImportedEvent> EVENTS = new ArrayList<>();

    @TestConfiguration
    static class Datasets {

        @EventListener
        void imported(FlashDataImportedEvent event) {
            EVENTS.add(event);
        }

        @Bean
        ImportDataset renames(JdbcTemplate jdbc) {
            return new ImportDataset() {
                @Override public String id() { return "renames"; }
                @Override public String permission() { return "ADMIN"; }

                @Override
                public List<ImportColumn> columns() {
                    return List.of(new ImportColumn("code", String.class), new ImportColumn("label", String.class));
                }

                @Override
                public void importRow(Map<String, Object> row) {
                    if (jdbc.update("update article set label = ? where code = ?", row.get("label"), row.get("code")) == 0) {
                        throw new IllegalArgumentException("Unknown article " + row.get("code"));
                    }
                }
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void empty() {
        jdbc.update("delete from article");
        jdbc.update("delete from team");
        EVENTS.clear();
    }

    private ResultActions send(String query, byte[] content) throws Exception {
        return mvc.perform(multipart("/api/articles/import" + query)
                .file(new MockMultipartFile("file", "articles", null, content)).with(BOSS)
                .header("X-Tenant-Id", "acme"));
    }

    private ResultActions send(String query, String csv) throws Exception {
        return send(query, csv.getBytes(StandardCharsets.UTF_8));
    }

    private long count() {
        return jdbc.queryForObject("select count(*) from article", Long.class);
    }

    @Test
    void theImportDatasetIsDocumented() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/docs/openapi.json"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/imports/renames'].post.requestBody").exists())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/imports/renames/template'].get").exists());
    }

    @Test
    void theTemplateListsWhatCanBeImported() throws Exception {
        mvc.perform(get("/api/articles/import/template").with(BOSS)).andExpect(status().isOk())
                .andExpect(content().string("﻿" + HEADER + "\r\n"));

        byte[] xlsx = mvc.perform(get("/api/articles/import/template?format=xlsx").with(BOSS))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        send("", xlsx).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/articles/import/template?format=pdf").with(BOSS)).andExpect(status().isBadRequest());
    }

    @Test
    void aDryRunReportsEveryRowInErrorAndWritesNothing() throws Exception {
        String file = """
                code,label,price,quantity,soldOn,visible,status
                A1,Pen,1.50,3,2026-03-31,true,ACTIVE
                A2,,1.50,3,,,
                A3,Ink,cheap,x,31/03/2026,maybe,OPEN
                A1,Twin,1,1,,,
                A1,Triplet,1,1,,,
                ,,1,1,,,
                A4,Good,1,1,,,
                """;
        send("?dryRun=true", file).andExpect(status().isOk())
                .andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.total").value(7))
                .andExpect(jsonPath("$.imported").value(0))
                .andExpect(jsonPath("$.errors[*].row", contains(3, 4, 4, 4, 4, 4, 5, 6, 7)))
                .andExpect(jsonPath("$.errors[0].column").value("label"))
                .andExpect(jsonPath("$.errors[1:6].column", contains("price", "quantity", "soldOn", "visible", "status")))
                .andExpect(jsonPath("$.errors[5].message", containsString("ACTIVE, CLOSED")))
                .andExpect(jsonPath("$.errors[6].message", containsStringIgnoringCase("duplicate")));
        assertThat(count()).isZero();
        assertThat(EVENTS).isEmpty();
    }

    @Test
    void byDefaultAFileIsImportedEntirelyOrNotAtAll() throws Exception {
        String twoGood = "code,label\nA1,Pen\nA2,Ink\n";
        send("", twoGood + "A3,\n").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.imported").value(0))
                .andExpect(jsonPath("$.errors", hasSize(1)));
        assertThat(count()).isZero();

        send("", twoGood).andExpect(status().isOk()).andExpect(jsonPath("$.imported").value(2));
        assertThat(count()).isEqualTo(2);
        assertThat(EVENTS).singleElement().satisfies(event -> {
            assertThat(event.entity()).isEqualTo("Article");
            assertThat(event.actor()).isEqualTo("boss");
            assertThat(event.rowCount()).isEqualTo(2);
        });
    }

    @Test
    void theRightRowsCanBeKept() throws Exception {
        send("?mode=partial&report=csv", "code,label\nA1,Pen\nA1,Twin\nA2,\nA3,Ink\n")
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(content().string(allOf(startsWith("﻿row,column,message\r\n3,code,"), containsString("\r\n4,label,"))));
        assertThat(jdbc.queryForList("select code from article order by code", String.class)).containsExactly("A1", "A3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"csv", "xlsx"})
    void anExportCanBeImportedBackUnchanged(String format) throws Exception {
        jdbc.update("insert into team(id, name) values (7, 'seven')");
        String insert = "insert into article(code, label, price, quantity, sold_on, seen_at, visible, status, team_id) "
                + "values (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        jdbc.update(insert, "001", "=SUM(1)", new BigDecimal("12.50"), 3, LocalDate.of(2026, 3, 31),
                LocalDateTime.of(2026, 3, 31, 8, 15), true, "ACTIVE", 7);
        jdbc.update(insert, "'=x", "a,\"b\"\n; é", null, 0, null, null, null, null, null);
        jdbc.update(insert, "''-1", "  spaces  ", new BigDecimal("-0.10"), -4, null, null, false, "CLOSED", null);
        String all = "select code, label, price, quantity, sold_on, seen_at, visible, status, team_id from article order by code";
        List<Map<String, Object>> before = jdbc.queryForList(all);

        byte[] file = mvc.perform(get("/api/articles/export?reimportable=true&format=" + format).with(BOSS))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        jdbc.update("delete from article");
        send("", file).andExpect(status().isOk()).andExpect(jsonPath("$.imported").value(3));

        assertThat(jdbc.queryForList(all)).isEqualTo(before);
    }

    @Test
    void filesTypedInExcelAreUnderstood() throws Exception {
        send("", "code;label;price\r\nA1;\"Pen; blue\";1.5\r\n").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select label from article", String.class)).isEqualTo("Pen; blue");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("code");
            header.createCell(1).setCellValue("label");
            header.createCell(3).setCellValue("soldOn");
            header.createCell(2).setCellValue("price");
            Row row = sheet.createRow(2);
            CellStyle date = workbook.createCellStyle();
            date.setDataFormat((short) 14);
            row.createCell(0).setCellValue(42);
            row.createCell(1).setCellValue("Ink");
            row.createCell(3).setCellValue(LocalDate.of(2026, 3, 31));
            row.getCell(3).setCellStyle(date);
            row.createCell(2).setCellValue(0.1);
            workbook.write(out);
        }
        send("", out.toByteArray()).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        assertThat(jdbc.queryForMap("select label, price, sold_on from article where code = '42'"))
                .containsEntry("LABEL", "Ink").containsEntry("PRICE", new BigDecimal("0.10"))
                .containsEntry("SOLD_ON", java.sql.Date.valueOf("2026-03-31"));
    }

    @Test
    void unusableFilesAreRefused() throws Exception {
        send("", "code,label,id\nA1,Pen,1\n").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("id")));
        send("", "code,code\nA1,A2\n").andExpect(status().isBadRequest());
        send("", "").andExpect(status().isBadRequest());
        send("", "code,label\nA1,Été\n".getBytes(Charset.forName("windows-1252"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("UTF-8")));
        send("", "PK not really a workbook").andExpect(status().isBadRequest());
        send("", "code,label\n" + "A,B\n".repeat(21)).andExpect(status().isPayloadTooLarge());
        send("?mode=some", "code,label\nA1,Pen\n").andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/articles/import").with(BOSS)).andExpect(status().isBadRequest());
        assertThat(count()).isZero();
    }

    @Test
    void importingNeedsTheRightToCreate() throws Exception {
        var file = new MockMultipartFile("file", "code,label\nA1,Pen\n".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/articles/import").file(file)).andExpect(status().isUnauthorized());
        mvc.perform(multipart("/api/articles/import").file(file).with(user("alice").roles("USER")))
                .andExpect(status().isForbidden());
        // not importable unless the entity says so
        mvc.perform(multipart("/api/teams/import").file(file).with(BOSS)).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/teams/export?format=csv&reimportable=true")).andExpect(status().isBadRequest());
    }

    @Test
    void anApplicationCanImportItsOwnWay() throws Exception {
        jdbc.update("insert into article(code, label, quantity) values ('A1', 'Pen', 0)");
        mvc.perform(get("/api/imports/renames/template").header("X-Tenant-Id", "acme").with(BOSS))
                .andExpect(content().string("﻿code,label\r\n"));
        var file = new MockMultipartFile("file", "code,label\nA1,Pencil\nA9,Ghost\n".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/imports/renames").file(file).header("X-Tenant-Id", "acme"))
                .andExpect(status().isUnauthorized());
        mvc.perform(multipart("/api/imports/renames").file(file).header("X-Tenant-Id", "acme").with(BOSS))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.errors[0].message").value("Unknown article A9"));
        assertThat(jdbc.queryForObject("select label from article", String.class)).isEqualTo("Pen");
    }
}
