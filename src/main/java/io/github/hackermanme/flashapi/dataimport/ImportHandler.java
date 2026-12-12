package io.github.hackermanme.flashapi.dataimport;

import io.github.hackermanme.flashapi.audit.FlashDataImportedEvent;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.export.CsvExporter;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import jakarta.persistence.EntityManager;
import jakarta.validation.ConstraintViolationException;
import org.hibernate.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.ClassUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

/** Imports CSV and XLSX files row by row. */
public final class ImportHandler {

    private static final Logger log = LoggerFactory.getLogger(ImportHandler.class);
    private static final int FLUSHED_ROWS = 100;
    private static final boolean VALIDATION = ClassUtils.isPresent(
            "jakarta.validation.ConstraintViolationException", ImportHandler.class.getClassLoader());

    private final int maxRows;
    private final TransactionOperations transaction;
    private final EntityManager entityManager;
    private final ApplicationEventPublisher events;

    /** @param partial keep the valid rows instead of refusing the whole file */
    public record Options(boolean dryRun, boolean partial, boolean csvReport) {}

    /** @param number as a spreadsheet shows it: the header is row 1 */
    private record Row(int number, Map<String, Object> values) {}

    private record RowError(int row, String column, String message) {}

    public ImportHandler(int maxRows, TransactionOperations transaction, EntityManager entityManager,
                         ApplicationEventPublisher events) {
        this.maxRows = maxRows;
        this.transaction = transaction;
        this.entityManager = entityManager;
        this.events = events;
    }

    /**
     * @param name  entity name or dataset id, for the audit
     * @param limit told how many rows are coming, throws to refuse them
     */
    public ResponseEntity<?> load(ImportDataset dataset, String name, MultipartFile file, Options options,
                                  String actor, IntConsumer limit) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Send the file as multipart/form-data, in a part named 'file'");
        }
        List<RowError> errors = new ArrayList<>();
        Table table = new Table(dataset, errors);
        try {
            read(file, table);
        } catch (TooManyRowsException e) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("status", 413, "error", e.getMessage()));
        }
        if (table.columns == null) throw new IllegalArgumentException("The first row must hold the column names");
        limit.accept(table.total);

        int imported = options.partial() && !options.dryRun()
                ? importEach(dataset, table.rows, errors)
                : importAll(dataset, table.rows, errors, options.dryRun());
        if (imported > 0) {
            log.info("FlashAPI: {} imported {} {} records", actor != null ? actor : "anonymous", imported, name);
            events.publishEvent(new FlashDataImportedEvent(name, imported, actor, TenantContext.get(), Instant.now()));
        }
        errors.sort(Comparator.comparingInt(RowError::row));
        return report(dataset.id(), options, table.total, imported, errors);
    }

    private static void read(MultipartFile file, Consumer<List<Object>> rows) throws IOException {
        // trust the content, not the name: XLSX files are ZIP archives
        boolean zip;
        try (InputStream in = file.getInputStream()) {
            zip = in.read() == 'P' && in.read() == 'K';
        }
        if (!zip) {
            CsvReader.read(file.getInputStream(), rows);
            return;
        }
        if (!ClassUtils.isPresent("org.apache.poi.xssf.eventusermodel.XSSFReader",
                ImportHandler.class.getClassLoader())) {
            throw new IllegalArgumentException(
                    "XLSX import requires Apache POI. Add 'org.apache.poi:poi-ooxml' to your dependencies.");
        }
        Path copy = Files.createTempFile("flashapi-import", ".xlsx");
        try {
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            XlsxReader.read(copy, rows);
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    /** All the rows in one transaction, committed only if none is refused. */
    private int importAll(ImportDataset dataset, List<Row> rows, List<RowError> errors, boolean dryRun) {
        return transaction.execute(status -> {
            // Spring cannot set savepoints in a Hibernate transaction: use its connection
            Session session = entityManager.unwrap(Session.class);
            int sinceClear = 0;
            for (Row row : rows) {
                // a refused row is undone alone, so that the next ones can be checked too
                Savepoint savepoint = session.doReturningWork(Connection::setSavepoint);
                try {
                    dataset.importRow(row.values());
                    entityManager.flush();
                } catch (RuntimeException e) {
                    errors.addAll(explain(row, e));
                    session.doWork(connection -> connection.rollback(savepoint));
                    entityManager.clear();
                }
                session.doWork(connection -> release(connection, savepoint));
                if (++sinceClear == FLUSHED_ROWS) {
                    entityManager.clear();
                    sinceClear = 0;
                }
            }
            if (dryRun || !errors.isEmpty()) {
                status.setRollbackOnly();
                return 0;
            }
            return rows.size();
        });
    }

    private static void release(Connection connection, Savepoint savepoint) {
        try {
            connection.releaseSavepoint(savepoint);
        } catch (SQLException e) {
            // Oracle and SQL Server have no release: the savepoints end with the transaction
            log.trace("Savepoint not released", e);
        }
    }

    /** Each row in its own transaction. */
    private int importEach(ImportDataset dataset, List<Row> rows, List<RowError> errors) {
        int imported = 0;
        for (Row row : rows) {
            try {
                transaction.executeWithoutResult(status -> dataset.importRow(row.values()));
                imported++;
            } catch (RuntimeException e) {
                errors.addAll(explain(row, e));
            }
        }
        return imported;
    }

    private static List<RowError> explain(Row row, RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (VALIDATION && Violations.in(cause)) return Violations.explain(row, cause);
        }
        return List.of(new RowError(row.number(), null, ErrorMessages.of(failure)));
    }

    /** Apart, because Bean Validation is optional. */
    private static final class Violations {

        static boolean in(Throwable failure) {
            return failure instanceof ConstraintViolationException;
        }

        static List<RowError> explain(Row row, Throwable failure) {
            return ((ConstraintViolationException) failure).getConstraintViolations().stream()
                    .map(v -> new RowError(row.number(), v.getPropertyPath().toString(), v.getMessage()))
                    .toList();
        }
    }

    private static ResponseEntity<?> report(String id, Options options, int total, int imported,
                                            List<RowError> errors) throws IOException {
        boolean refused = !errors.isEmpty() && !options.partial() && !options.dryRun();
        var response = ResponseEntity.status(refused ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.OK);
        if (options.csvReport()) {
            StringWriter csv = new StringWriter();
            csv.write('﻿');
            CsvExporter.writeLine(csv, List.of("row", "column", "message"));
            for (RowError error : errors) {
                CsvExporter.writeLine(csv, List.of(String.valueOf(error.row()),
                        CsvExporter.cellText(error.column()), CsvExporter.cellText(error.message())));
            }
            return response.header("Content-Type", "text/csv; charset=UTF-8")
                    .header("Content-Disposition", "attachment; filename=\"" + id + "_errors.csv\"")
                    .body(csv.toString().getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dryRun", options.dryRun());
        body.put("total", total);
        body.put("imported", imported);
        body.put("errors", errors.stream().map(error -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("row", error.row());
            if (error.column() != null) item.put("column", error.column());
            item.put("message", error.message());
            return item;
        }).toList());
        return response.body(body);
    }

    /** Checks the header, then converts the rows as they are read. */
    private final class Table implements Consumer<List<Object>> {

        private final Map<String, ImportColumn> known;
        private final List<RowError> errors;
        private final List<Row> rows = new ArrayList<>();
        private List<ImportColumn> columns;
        private int number;
        private int total;

        Table(ImportDataset dataset, List<RowError> errors) {
            this.known = dataset.columns().stream()
                    .collect(Collectors.toMap(ImportColumn::name, Function.identity(), (a, b) -> a, LinkedHashMap::new));
            this.errors = errors;
        }

        @Override
        public void accept(List<Object> cells) {
            number++;
            if (columns == null) {
                columns = header(cells);
                return;
            }
            if (cells.stream().allMatch(cell -> cell.toString().isBlank())) return;
            if (++total > maxRows) throw new TooManyRowsException(maxRows);

            int before = errors.size();
            Map<String, Object> values = new HashMap<>();
            for (int i = 0; i < Math.max(cells.size(), columns.size()); i++) {
                Object cell = i < cells.size() ? cells.get(i) : "";
                ImportColumn column = i < columns.size() ? columns.get(i) : null;
                if (column == null) {
                    if (!cell.toString().isBlank()) {
                        errors.add(new RowError(number, null, "Cell " + (i + 1) + " has no column name"));
                    }
                    continue;
                }
                try {
                    Object value = Cells.convert(cell, column.type());
                    // nothing to put in a primitive: leave its default
                    if (value != null || !column.type().isPrimitive()) values.put(column.name(), value);
                } catch (IllegalArgumentException e) {
                    errors.add(new RowError(number, column.name(), e.getMessage()));
                }
            }
            if (errors.size() == before) rows.add(new Row(number, values));
        }

        private List<ImportColumn> header(List<Object> cells) {
            List<ImportColumn> found = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Object cell : cells) {
                String name = cell.toString().trim();
                ImportColumn column = known.get(name);
                if (column == null && !name.isEmpty()) {
                    throw new IllegalArgumentException("Unknown column '" + name + "'. Expected: " + known.keySet());
                }
                if (column != null && !seen.add(name)) {
                    throw new IllegalArgumentException("Column '" + name + "' appears twice");
                }
                found.add(column);
            }
            if (seen.isEmpty()) throw new IllegalArgumentException("The first row must hold the column names");
            return found;
        }
    }
}
