package io.github.hackermanme.flashapi.export;

import io.github.hackermanme.flashapi.audit.FlashDataExportedEvent;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.Temporal;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.stream.Stream;

/** Writes exports row by row, from an entity or an {@link ExportDataset}. */
public final class ExportHandler {

    private static final Logger log = LoggerFactory.getLogger(ExportHandler.class);
    private static final DateTimeFormatter TIMESTAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final int maxRows;
    private final String reportsPath;
    private final ApplicationEventPublisher events;
    private final MessageSource messages;
    private final BrandingProvider brandingProvider;
    private final TransactionOperations readOnlyTransaction;
    private final ExportJobs jobs;
    private final String jobsPath;

    /**
     * @param brandingProvider null to print no identity on PDF documents
     * @param jobs             null to send every export right away
     * @param jobsPath         where users find their background exports
     */
    public ExportHandler(int maxRows, String reportsPath, ApplicationEventPublisher events, MessageSource messages,
                         BrandingProvider brandingProvider, TransactionOperations readOnlyTransaction,
                         ExportJobs jobs, String jobsPath) {
        this.maxRows = maxRows;
        this.reportsPath = reportsPath;
        this.events = events;
        this.messages = messages;
        this.brandingProvider = brandingProvider;
        this.readOnlyTransaction = readOnlyTransaction;
        this.jobs = jobs;
        this.jobsPath = jobsPath;
    }

    /** Null when the file has been sent, otherwise the response to send. */
    public ResponseEntity<?> export(EntityMetadata meta, List<ExportColumn<Object>> columns, ExportFormat format,
                                    Map<String, String> filters, RowSource<Object> rows, String actor,
                                    HttpServletResponse response) throws IOException {
        ExportTexts texts = texts();
        // data files keep the field names, documents show labels
        List<String> headers = columns.stream().map(column -> format == ExportFormat.PDF
                ? texts.label(meta.entityName(), column.name()) : column.name()).toList();
        var table = new ExportTable<>(meta.path(), meta.entityName(), columns, headers, Map.copyOf(filters),
                row -> false, templatePath(meta.path()), texts, branding(format, texts.locale()));
        return send(meta.entityName(), table, format, rows, actor, response);
    }

    /** Null when the file has been sent, otherwise the response to send. */
    public <T> ResponseEntity<?> export(ExportDataset<T> dataset, ExportFormat format, Map<String, String> filters,
                                        String actor, HttpServletResponse response) throws IOException {
        Map<String, String> given = Map.copyOf(filters);
        ExportTexts texts = texts();
        List<ExportColumn<T>> columns = dataset.columns();
        var table = new ExportTable<>(dataset.id(), dataset.title(), columns,
                columns.stream().map(column -> texts.label(dataset.id(), column.name())).toList(), given,
                dataset::emphasized, templatePath(dataset.id()), texts, branding(format, texts.locale()));
        return send(dataset.id(), table, format, new DatasetRows<>(dataset, given), actor, response);
    }

    private <T> ResponseEntity<?> send(String name, ExportTable<T> table, ExportFormat format, RowSource<T> rows,
                                       String actor, HttpServletResponse response) throws IOException {
        validateFormatAvailability(format);
        String filename = table.id() + "_" + LocalDateTime.now().format(TIMESTAMP_FMT) + "." + format.extension();

        // without a user, nobody could be allowed to fetch the file later
        if (jobs != null && actor != null && jobs.handles(rows.count())) {
            return jobs.submit(actor, name, format, filename, out -> write(name, table, format, rows, actor, out))
                    .<ResponseEntity<?>>map(job -> ResponseEntity.accepted()
                            .location(URI.create(url(job))).body(describe(job)))
                    .orElseGet(() -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of(
                            "status", 429, "error", "Too many exports running, wait for one to finish")));
        }

        write(name, table, format, rows, actor, new Download(response, format.contentType(), filename));
        response.flushBuffer();
        return null;
    }

    /** What the owner of a background export gets to know about it. */
    public Map<String, Object> describe(ExportJob job) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", job.id());
        body.put("name", job.name());
        body.put("format", job.format().extension());
        body.put("status", job.status());
        body.put("rows", job.rows());
        body.put("createdAt", job.createdAt().toString());
        if (job.finishedAt() != null) body.put("finishedAt", job.finishedAt().toString());
        if (job.error() != null) body.put("error", job.error());
        if (job.status() == ExportJob.Status.DONE) body.put("file", url(job) + "/file");
        return body;
    }

    private String url(ExportJob job) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path(jobsPath).pathSegment(job.id()).toUriString();
    }

    /** Returns the number of rows written. */
    private <T> int write(String name, ExportTable<T> table, ExportFormat format, RowSource<T> source,
                          String actor, OutputStream out) throws IOException {
        Meter<T> meter = new Meter<>(name, maxRows);
        boolean complete = false;
        try {
            source.read(rows -> {
                meter.rows = rows;
                switch (format) {
                    case CSV -> CsvExporter.write(out, table, meter);
                    case XLSX -> ExcelExporter.write(out, table, meter);
                    case PDF -> PdfExporter.write(out, table, meter, source::count);
                }
            });
            complete = true;
            return meter.count;
        } finally {
            // an interrupted download is traced as well: part of the data is gone
            if (complete || meter.count > 0) trace(name, table, format, meter.count, actor, complete);
        }
    }

    private void trace(String name, ExportTable<?> table, ExportFormat format, int rows, String actor,
                       boolean complete) {
        log.info("FlashAPI: {} exported {} {} records as {}, filtered on {}{}", actor != null ? actor : "anonymous",
                rows, name, format, table.filters().keySet(), complete ? "" : " (interrupted)");
        events.publishEvent(new FlashDataExportedEvent(name, format.extension(), table.filters(), rows, actor,
                TenantContext.get(), Instant.now(), complete));
    }

    private ExportTexts texts() {
        return new ExportTexts(messages, LocaleContextHolder.getLocale(),
                LocaleContextHolder.getTimeZone().toZoneId());
    }

    private Branding branding(ExportFormat format, Locale locale) {
        if (format != ExportFormat.PDF || brandingProvider == null) return Branding.NONE;
        Branding branding = brandingProvider.brandingFor(TenantContext.get(), locale);
        return branding == null ? Branding.NONE : branding;
    }

    /** A file to fill in and import: the column names and nothing else. */
    public ResponseEntity<?> template(String id, List<String> columns, ExportFormat format,
                                      HttpServletResponse response) throws IOException {
        if (format != ExportFormat.CSV && format != ExportFormat.XLSX) {
            throw new IllegalArgumentException("Invalid 'format' parameter. Supported: csv, xlsx");
        }
        validateFormatAvailability(format);
        var table = new ExportTable<>(id, id, columns.stream().map(name -> ExportColumn.text(name, row -> null)).toList(),
                columns, Map.of(), row -> false, null, texts(), Branding.NONE);
        var out = new Download(response, format.contentType(), id + "_template." + format.extension());
        if (format == ExportFormat.CSV) CsvExporter.write(out, table, Collections.emptyIterator());
        else ExcelExporter.write(out, table, Collections.emptyIterator());
        response.flushBuffer();
        return null;
    }

    public static ExportColumn<Object> column(FieldMetadata field) {
        return new ExportColumn<>(field.name(), typeOf(ClassUtils.resolvePrimitiveIfNecessary(field.type())), row -> {
            try {
                return field.javaField().get(row);
            } catch (IllegalAccessException e) {
                return null;
            }
        }, false);
    }

    private static ExportColumn.Type typeOf(Class<?> type) {
        if (type == BigDecimal.class || type == Double.class || type == Float.class) return ExportColumn.Type.AMOUNT;
        if (type == Boolean.class) return ExportColumn.Type.BOOLEAN;
        if (Temporal.class.isAssignableFrom(type) || java.util.Date.class.isAssignableFrom(type)) {
            return ExportColumn.Type.DATE;
        }
        return Number.class.isAssignableFrom(type) ? ExportColumn.Type.CODE : ExportColumn.Type.TEXT;
    }

    private String templatePath(String name) {
        if (reportsPath == null || reportsPath.isBlank()) return null;
        String template = (reportsPath.endsWith("/") ? reportsPath : reportsPath + "/") + name + ".jrxml";
        return Thread.currentThread().getContextClassLoader().getResource(template) != null ? template : null;
    }

    private static void validateFormatAvailability(ExportFormat format) {
        if (format == ExportFormat.XLSX && !isPresent("org.apache.poi.xssf.streaming.SXSSFWorkbook")) {
            throw new ExportUnavailableException(
                    "Excel export requires Apache POI. Add 'org.apache.poi:poi-ooxml' to your dependencies.");
        }
        if (format == ExportFormat.PDF && !isPresent("net.sf.jasperreports.engine.JasperReport")) {
            throw new ExportUnavailableException(
                    "PDF export requires JasperReports. Add 'net.sf.jasperreports:jasperreports' to your dependencies.");
        }
    }

    private static boolean isPresent(String className) {
        return ClassUtils.isPresent(className, ExportHandler.class.getClassLoader());
    }

    private final class DatasetRows<T> implements RowSource<T> {

        private final ExportDataset<T> dataset;
        private final Map<String, String> filters;

        DatasetRows(ExportDataset<T> dataset, Map<String, String> filters) {
            this.dataset = dataset;
            this.filters = filters;
        }

        @Override
        public long count() {
            return dataset.count(filters);
        }

        @Override
        public void read(Reader<T> reader) throws IOException {
            try {
                readOnlyTransaction.executeWithoutResult(status -> {
                    try (Stream<T> rows = dataset.rows(filters)) {
                        reader.accept(rows.iterator());
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
            } catch (UncheckedIOException e) {
                throw e.getCause();
            }
        }
    }

    /** Counts the rows going through and stops at the configured maximum. */
    private static final class Meter<T> implements Iterator<T> {

        private final String name;
        private final int max;
        private Iterator<T> rows;
        private int count;

        Meter(String name, int max) {
            this.name = name;
            this.max = max;
        }

        @Override
        public boolean hasNext() {
            if (!rows.hasNext()) return false;
            if (max <= 0 || count < max) return true;
            log.warn("FlashAPI: export of {} truncated at {} rows (flashapi.export.max-rows)", name, max);
            return false;
        }

        @Override
        public T next() {
            if (max > 0 && count >= max) throw new NoSuchElementException();
            T row = rows.next();
            count++;
            return row;
        }
    }

    /** Turns the response into a download at the first byte: a failure before that stays a plain error. */
    private static final class Download extends OutputStream {

        private final HttpServletResponse response;
        private final String contentType;
        private final String filename;
        private OutputStream out;

        Download(HttpServletResponse response, String contentType, String filename) {
            this.response = response;
            this.contentType = contentType;
            this.filename = filename;
        }

        private OutputStream open() throws IOException {
            if (out == null) {
                response.setContentType(contentType);
                response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
                out = response.getOutputStream();
            }
            return out;
        }

        @Override
        public void write(int b) throws IOException {
            open().write(b);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            open().write(bytes, offset, length);
        }

        @Override
        public void flush() throws IOException {
            if (out != null) out.flush();
        }
    }
}
