package com.example.exporting;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashExportExclude;
import jakarta.persistence.*;
import org.apache.poi.ss.usermodel.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import support.WithMockMvc;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** What is in the files, for values that spreadsheets and PDF documents find hard. */
@SpringBootTest(classes = ExportValuesTest.App.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:exporting;DB_CLOSE_DELAY=-1", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@WithMockMvc
class ExportValuesTest {

    enum Status { OPEN }

    @SpringBootApplication
    @EnableFlashApi
    static class App {
        @Bean
        SecurityFilterChain open(HttpSecurity http) throws Exception {
            return http.csrf(csrf -> csrf.disable()).authorizeHttpRequests(all -> all.anyRequest().permitAll()).build();
        }
    }

    @Entity(name = "Shelf")
    @FlashEntity
    static class Shelf {
        @Id @GeneratedValue Long id;
        String label;
    }

    @Entity(name = "Parcel")
    @FlashEntity(importable = true)
    static class Parcel {
        @Id @GeneratedValue Long id;
        String name;
        @Lob String note;
        Status status;
        LocalDate sentOn;
        LocalDateTime packedAt;
        Instant scannedAt;
        LocalTime pickup;
        LocalDate founded;
        Boolean fragile;
        @FlashExportExclude String secret;
        @ManyToOne(fetch = FetchType.LAZY) Shelf shelf;
        @FlashExportExclude @ManyToOne(fetch = FetchType.LAZY) Shelf origin;
    }

    @Autowired MockMvc mvc;
    @Autowired EntityManager em;
    @Autowired TransactionTemplate transaction;
    private Long shelf;

    @BeforeEach
    void aParcel() {
        transaction.executeWithoutResult(status -> {
            em.createQuery("delete from Parcel").executeUpdate();
            Shelf place = new Shelf();
            place.label = "A1";
            em.persist(place);
            Parcel parcel = new Parcel();
            parcel.name = "=1+1; \"été\"";
            parcel.note = "long ".repeat(10_000);
            parcel.status = Status.OPEN;
            parcel.sentOn = LocalDate.of(2026, 1, 2);
            parcel.packedAt = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
            parcel.scannedAt = Instant.parse("2026-01-02T03:04:05Z");
            parcel.pickup = LocalTime.of(18, 30);
            parcel.founded = LocalDate.of(1850, 6, 1);
            parcel.fragile = true;
            parcel.secret = "hidden from files";
            parcel.shelf = parcel.origin = place;
            em.persist(parcel);
            shelf = place.id;
        });
    }

    private MockHttpServletResponse export(String query) throws Exception {
        return mvc.perform(get(URI.create("/api/parcels/export?" + query))).andReturn().getResponse();
    }

    private Map<String, Cell> workbook(String query) throws Exception {
        MockHttpServletResponse response = export("format=xlsx" + query);
        assertThat(response.getStatus()).isEqualTo(200);
        Sheet sheet = WorkbookFactory.create(new ByteArrayInputStream(response.getContentAsByteArray())).getSheetAt(0);
        Map<String, Cell> cells = new HashMap<>();
        sheet.getRow(0).forEach(header -> cells.put(header.getStringCellValue(), sheet.getRow(1).getCell(header.getColumnIndex())));
        return cells;
    }

    private String csv(String query) throws Exception {
        MockHttpServletResponse response = export("format=csv" + query);
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void datesAreDatesInAWorkbook() throws Exception {
        Map<String, Cell> cells = workbook("");
        for (String name : new String[]{"sentOn", "packedAt", "scannedAt", "pickup"}) {
            assertThat(DateUtil.isCellDateFormatted(cells.get(name))).as(name).isTrue();
        }
        assertThat(cells.get("sentOn").getLocalDateTimeCellValue()).isEqualTo("2026-01-02T00:00");
        assertThat(cells.get("packedAt").getLocalDateTimeCellValue()).isEqualTo("2026-01-02T03:04:05");
        assertThat(cells.get("pickup").getLocalDateTimeCellValue().toLocalTime()).isEqualTo("18:30");
        assertThat(cells.get("founded").getStringCellValue()).as("before the first Excel date").startsWith("1850-");
        assertThat(cells.get("fragile").getBooleanCellValue()).isTrue();
    }

    @Test
    void aTextLongerThanACellIsCutNotRefused() throws Exception {
        assertThat(workbook("").get("note").getStringCellValue()).hasSize(32_767);
    }

    @Test
    void aWorkbookCanBeImportedBack() throws Exception {
        Map<String, Cell> cells = workbook("&reimportable=true");
        assertThat(cells.get("packedAt").getStringCellValue()).isEqualTo("2026-01-02T03:04:05");
        assertThat(cells.get("scannedAt").getStringCellValue()).isEqualTo("2026-01-02T03:04:05Z");
        assertThat(cells.get("shelfId").getNumericCellValue()).isEqualTo(shelf.doubleValue());
    }

    @Test
    void theColumnsAskedForComeInThatOrder() throws Exception {
        assertThat(csv("&fields=status,name,unknown").lines().toList())
                .containsExactly("\uFEFFstatus,name", "OPEN,\"'=1+1; \"\"été\"\"\"");
    }

    @Test
    void theKeyOfARelationIsGivenWhenAskedFor() throws Exception {
        assertThat(csv("")).doesNotContain("shelfId");
        assertThat(csv("&fields=id,shelfId").lines().skip(1).findFirst().orElseThrow()).endsWith("," + shelf);
    }

    @Test
    void anExcludedColumnCannotBeAskedFor() throws Exception {
        for (String field : new String[]{"secret", "originId", "nothing"}) {
            MockHttpServletResponse response = export("format=csv&fields=" + field);
            assertThat(response.getStatus()).isEqualTo(400);
            assertThat(response.getContentAsString()).contains("INVALID_PARAMETER").doesNotContain("secret,", "originId,");
        }
    }

    @Test
    void theSearchOfTheListAppliesToTheFile() throws Exception {
        assertThat(csv("&search=nothing").lines()).hasSize(1);
        assertThat(csv("&search=%C3%A9t%C3%A9&fields=name").lines()).hasSize(2);
        assertThat(csv("&search=LONG&fields=name").lines()).as("in a long text").hasSize(2);
        assertThat(csv("&note.contains=Long&fields=name").lines()).hasSize(2);
    }

    @Test
    void aLongTextFitsInADocument() throws Exception {
        MockHttpServletResponse response = export("format=pdf&fields=name,note,sentOn");
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(new PdfTextExtractor(new PdfReader(response.getContentAsByteArray())).getTextFromPage(1)).contains("été");
    }
}
