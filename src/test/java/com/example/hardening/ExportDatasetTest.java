package com.example.hardening;

import io.github.hackermanme.flashapi.export.ExportColumn;
import io.github.hackermanme.flashapi.export.ExportDataset;
import jakarta.persistence.EntityManager;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {ConsumerApp.class, ExportDatasetTest.Reports.class},
        properties = {"spring.datasource.url=jdbc:h2:mem:datasets;DB_CLOSE_DELAY=-1", "flashapi.tenant.source=header"})
@WithMockMvc
class ExportDatasetTest {

    private static final int MANY = 120_000;
    private static final RequestPostProcessor BOSS = user("boss").roles("ADMIN");

    record Balance(String account, BigDecimal amount, boolean subtotal) {}

    @TestConfiguration
    static class Reports {
        @Bean
        ExportDataset<Balance> balances() {
            return new ExportDataset<>() {
                @Override public String id() { return "balances"; }
                @Override public String title() { return "Account balances"; }
                @Override public String permission() { return "ADMIN"; }
                @Override public Set<String> filters() { return Set.of("rows"); }
                @Override public long count(Map<String, String> filters) { return rowCount(filters); }
                @Override public boolean emphasized(Balance row) { return row.subtotal(); }

                @Override
                public List<ExportColumn<Balance>> columns() {
                    return List.of(ExportColumn.code("account", Balance::account),
                            ExportColumn.<Balance>amount("amount", Balance::amount).withTotal());
                }

                @Override
                public Stream<Balance> rows(Map<String, String> filters) {
                    return LongStream.rangeClosed(1, rowCount(filters))
                            .mapToObj(i -> new Balance("00" + i, new BigDecimal("1.50"), i == 2));
                }

                private long rowCount(Map<String, String> filters) {
                    return Long.parseLong(filters.getOrDefault("rows", "3"));
                }
            };
        }
    }

    @Autowired MockMvc mvc;

    /** The application has multi-tenant entities: every export needs a tenant. */
    private static MockHttpServletRequestBuilder get(String url) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url).header("X-Tenant-Id", "acme");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired io.github.hackermanme.flashapi.service.GenericCrudService crudService;

    @BeforeEach
    void manyTeams() {
        if (jdbc.queryForObject("select count(*) from team", Long.class) < MANY) {
            jdbc.update("insert into team(name) select 'team-' || x from system_range(1, " + MANY + ")");
        }
    }

    @Test
    void theDatasetIsDocumented() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/docs/openapi.json"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/exports/balances'].get.parameters[*].name").value(org.hamcrest.Matchers.contains("format", "rows")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/exports/jobs']").doesNotExist());
    }

    @Test
    void aDatasetNeedsATenantWhenTheApplicationHasSome() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/exports/balances?format=csv").with(BOSS))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Tenant context required"));
    }

    @Test
    void aDatasetNeedsItsPermissionAndDeclaredFilters() throws Exception {
        mvc.perform(get("/api/exports/balances?format=csv")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/exports/balances?format=csv").with(user("alice").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/exports/nothing?format=csv").with(BOSS)).andExpect(status().isNotFound());
        mvc.perform(get("/api/exports/balances?format=doc").with(BOSS)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/exports/balances?format=csv&account=1").with(BOSS))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("rows")));
    }

    @Test
    void aDatasetIsExportedWithTotalsAndEmphasis() throws Exception {
        mvc.perform(get("/api/exports/balances?format=csv").with(BOSS))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString("balances_")))
                .andExpect(content().string("﻿account,amount\r\n001,1.50\r\n002,1.50\r\n003,1.50\r\n"));

        byte[] file = mvc.perform(get("/api/exports/balances?format=xlsx").with(BOSS))
                .andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            Sheet sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("001");
            assertThat(bold(sheet.getRow(1))).isFalse();
            assertThat(bold(sheet.getRow(2))).isTrue();
            assertThat(sheet.getRow(4).getCell(1).getNumericCellValue()).isEqualTo(4.5);
        }
    }

    private static boolean bold(Row row) {
        return ((XSSFCellStyle) row.getCell(0).getCellStyle()).getFont().getBold();
    }

    @Test
    void largeFilesAreCompleteInEveryFormat() throws Exception {
        String csv = mvc.perform(get("/api/exports/balances?format=csv&rows=" + MANY).with(BOSS))
                .andReturn().getResponse().getContentAsString();
        assertThat(csv.lines().count()).isEqualTo(MANY + 1);

        Set<String> names = new HashSet<>();
        mvc.perform(get("/api/teams/export?format=csv")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().lines().skip(1)
                .forEach(line -> assertThat(names.add(line)).as("row exported twice: " + line).isTrue());
        assertThat(names).hasSize(MANY);

        mvc.perform(get("/api/teams/export?format=xlsx")).andExpect(status().isOk());
    }

    @Test
    void entityRowsAreNotKeptInMemory() throws Exception {
        var team = io.github.hackermanme.flashapi.registry.EntityScanner.scan(new String[]{"com.example.hardening"},
                        new io.github.hackermanme.flashapi.autoconfigure.FlashProperties(), type -> false)
                .stream().filter(meta -> meta.entityName().equals("Team")).findFirst().orElseThrow();
        int[] seen = {0};
        int[] peak = {0};

        crudService.readRows(team, new HashMap<>(), Sort.unsorted(), rows -> {
            while (rows.hasNext()) {
                rows.next();
                if (++seen[0] % 97 == 0) {
                    peak[0] = Math.max(peak[0],
                            entityManager.unwrap(Session.class).getStatistics().getEntityCount());
                }
            }
        });

        assertThat(seen[0]).isEqualTo(MANY);
        assertThat(peak[0]).isLessThanOrEqualTo(1000);
    }

    @Test
    void anErrorBeforeTheFirstByteStaysAnError() throws Exception {
        mvc.perform(get("/api/teams/export?format=csv&id=abc"))
                .andExpect(status().isBadRequest())
                .andExpect(header().doesNotExist("Content-Disposition"));
        mvc.perform(get("/api/exports/balances?format=csv&rows=abc").with(BOSS))
                .andExpect(status().isBadRequest())
                .andExpect(header().doesNotExist("Content-Disposition"));
    }
}
