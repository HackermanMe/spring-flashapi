package com.example.hardening;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import io.github.hackermanme.flashapi.export.Branding;
import io.github.hackermanme.flashapi.export.BrandingProvider;
import io.github.hackermanme.flashapi.export.ExportColumn;
import io.github.hackermanme.flashapi.export.ExportDataset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.test.web.servlet.MockMvc;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest(classes = {ConsumerApp.class, ExportPdfTest.Documents.class, ExportPdfTest.Templates.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:pdf;DB_CLOSE_DELAY=-1",
        "flashapi.tenant.trust-header=true"
})
@WithMockMvc
class ExportPdfTest {

    record Line(String label, BigDecimal amount, LocalDate day, boolean paid) {}

    @TestConfiguration
    static class Documents {

        @Bean
        StaticMessageSource messageSource() {
            StaticMessageSource messages = new StaticMessageSource();
            messages.addMessage("flashapi.journal.amount", Locale.FRENCH, "Montant");
            return messages;
        }

        @Bean
        BrandingProvider branding() {
            return (tenant, locale) -> "acme".equals(tenant)
                    ? new Branding(logo(), "Acme SA", List.of("1 rue du Port", "RCCM 42"),
                            List.of("Le comptable"), "Document interne")
                    : null;
        }

        private static byte[] logo() {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB), "png", out);
                return out.toByteArray();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        @Bean
        ExportDataset<Line> journal() {
            return new ExportDataset<>() {
                @Override public String id() { return "journal"; }
                @Override public String title() { return "Journal"; }
                @Override public String permission() { return "permitAll"; }
                @Override public Set<String> filters() { return Set.of("rows", "note"); }
                @Override public long count(Map<String, String> filters) { return size(filters); }

                @Override
                public List<ExportColumn<Line>> columns() {
                    return List.of(ExportColumn.text("label", Line::label),
                            ExportColumn.<Line>amount("amount", Line::amount).withTotal(),
                            ExportColumn.date("day", Line::day), ExportColumn.bool("paid", Line::paid));
                }

                @Override
                public Stream<Line> rows(Map<String, String> filters) {
                    return IntStream.range(0, size(filters)).mapToObj(i -> new Line("ligne " + i,
                            new BigDecimal("1234.50"), LocalDate.of(2026, 3, 31), true));
                }

                private int size(Map<String, String> filters) {
                    return Integer.parseInt(filters.getOrDefault("rows", "2"));
                }
            };
        }
    }

    record Invoice(Long id, BigDecimal amount, String status) {}

    @TestConfiguration
    static class Templates {
        @Bean
        ExportDataset<Invoice> invoices() {
            return new ExportDataset<>() {
                @Override public String id() { return "invoices"; }
                @Override public String title() { return "Invoices"; }
                @Override public String permission() { return "permitAll"; }
                @Override public long count(Map<String, String> filters) { return 1; }

                @Override
                public List<ExportColumn<Invoice>> columns() {
                    return List.of(ExportColumn.text("id", Invoice::id),
                            ExportColumn.amount("amount", Invoice::amount),
                            ExportColumn.text("status", Invoice::status));
                }

                @Override
                public Stream<Invoice> rows(Map<String, String> filters) {
                    return Stream.of(new Invoice(7L, new BigDecimal("1234.5"), "paid"));
                }
            };
        }
    }

    @Autowired MockMvc mvc;

    private byte[] file(String url, String tenant, Locale locale) throws Exception {
        return mvc.perform(get(java.net.URI.create(url)).header("X-Tenant-Id", tenant).locale(locale))
                .andReturn().getResponse().getContentAsByteArray();
    }

    private String pdf(String url, String tenant, Locale locale) throws Exception {
        byte[] file = file(url, tenant, locale);
        PdfReader reader = new PdfReader(file);
        StringBuilder text = new StringBuilder();
        for (int page = 1; page <= reader.getNumberOfPages(); page++) {
            text.append(new PdfTextExtractor(reader).getTextFromPage(page)).append('\n');
        }
        return text.toString().replace(' ', ' ').replaceAll("\\s+", " ").replace(" /", "/").replace("/ ", "/");
    }

    @Test
    void theDocumentSpeaksTheReadersLanguage() throws Exception {
        assertThat(pdf("/api/exports/journal?format=pdf&rows=2", "other", Locale.FRENCH))
                .contains("Généré le", "Filtres : rows = 2", "Montant", "1 234,50", "31/03/2026", "Oui",
                        "2 469,00", "Page 1/1")
                .doesNotContain("Acme");
        assertThat(pdf("/api/exports/journal?format=pdf&rows=2", "other", Locale.US))
                .contains("Generated on", "Filters: rows = 2", "amount", "1,234.50", "3/31/26", "Yes", "2,469.00");
    }

    /** invoices.jrxml is the example of docs/pdf-templates.md. */
    @Test
    void theTemplateOfTheApplicationIsUsed() throws Exception {
        assertThat(pdf("/api/exports/invoices?format=pdf", "other", Locale.US))
                .contains("Invoice Report", "Total: 1", "1,234.50", "paid", "Page 1");
    }

    @Test
    void filtersArePrintedAsTheyWereSent() throws Exception {
        assertThat(pdf("/api/exports/journal?format=pdf&note=%7B0%7D'%7Bx'", "other", Locale.US)).contains("note = {0}'{x'");
    }

    @Test
    void headersAndTotalsAreBold() throws Exception {
        assertThat(new String(file("/api/exports/journal?format=pdf", "other", Locale.US), "ISO-8859-1"))
                .contains("/Helvetica-Bold");
    }

    @Test
    void theDocumentCarriesTheTenantsIdentity() throws Exception {
        assertThat(pdf("/api/exports/journal?format=pdf", "acme", Locale.FRENCH))
                .contains("Acme SA", "1 rue du Port", "RCCM 42", "Le comptable", "Document interne");
    }

    @Test
    void anEmptyDocumentExplainsItself() throws Exception {
        assertThat(pdf("/api/exports/journal?format=pdf&rows=0", "other", Locale.FRENCH))
                .contains("label", "Montant", "Aucune donnée ne correspond à cette demande.")
                .doesNotContain("Total");
    }

    @Test
    void longDocumentsAreNumbered() throws Exception {
        assertThat(pdf("/api/exports/journal?format=pdf&rows=2000", "other", Locale.FRENCH))
                .contains("Page 2/", "ligne 1999", "2 469 000,00");
    }
}
