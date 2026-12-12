package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.dataimport.ImportColumn;
import io.github.hackermanme.flashapi.dataimport.ImportDataset;
import io.github.hackermanme.flashapi.dataimport.ImportHandler;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.export.ExportFormat;
import io.github.hackermanme.flashapi.export.ExportHandler;
import io.github.hackermanme.flashapi.guard.FeatureGuardHandler;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/** The template and the import of one entity, or of one {@link ImportDataset} bean. */
public final class ImportEndpoint {

    private final ImportDataset dataset;
    private final EntityMetadata metadata;
    private final RequestGate gate;
    private final ImportHandler importHandler;
    private final ExportHandler exportHandler;
    private final SecurityEvaluator securityEvaluator;
    private final FeatureGuardHandler featureGuardHandler;
    private final Runnable afterImport;

    /** @param metadata null for an application dataset */
    ImportEndpoint(ImportDataset dataset, EntityMetadata metadata, RequestGate gate, ImportHandler importHandler,
                   ExportHandler exportHandler, SecurityEvaluator securityEvaluator,
                   FeatureGuardHandler featureGuardHandler, Runnable afterImport) {
        this.dataset = dataset;
        this.metadata = metadata;
        this.gate = gate;
        this.importHandler = importHandler;
        this.exportHandler = exportHandler;
        this.securityEvaluator = securityEvaluator;
        this.featureGuardHandler = featureGuardHandler;
        this.afterImport = afterImport;
    }

    public ResponseEntity<?> template(HttpServletRequest request, HttpServletResponse response,
                                      @RequestParam(value = "format", defaultValue = "csv") String format)
            throws IOException {
        return pass("importTemplate", request, response, () -> exportHandler.template(dataset.id(),
                dataset.columns().stream().map(ImportColumn::name).toList(), ExportFormat.require(format, ExportFormat.CSV, ExportFormat.XLSX), response));
    }

    public ResponseEntity<?> load(HttpServletRequest request, HttpServletResponse response,
                                  @RequestParam(value = "file", required = false) MultipartFile file,
                                  @RequestParam(value = "dryRun", defaultValue = "false") String dryRun,
                                  @RequestParam(value = "mode", defaultValue = "all") String mode,
                                  @RequestParam(value = "report", defaultValue = "json") String report)
            throws IOException {
        var options = new ImportHandler.Options(oneOf("dryRun", dryRun, "false", "true"),
                oneOf("mode", mode, "all", "partial"), oneOf("report", report, "json", "csv"));
        return pass("import", request, response, () -> {
            ResponseEntity<?> result = importHandler.load(dataset,
                    metadata != null ? metadata.entityName() : dataset.id(), file, options,
                    securityEvaluator.currentActor(), rows -> {
                        if (metadata != null) featureGuardHandler.checkLimit(metadata, request, rows);
                    });
            afterImport.run();
            return result;
        });
    }

    private ResponseEntity<?> pass(String operation, HttpServletRequest request, HttpServletResponse response,
                                   RequestGate.Action action) throws IOException {
        return metadata != null
                ? gate.pass(metadata, CrudOperation.CREATE, operation, request, response, action)
                : gate.pass(dataset.permission(), dataset.id(), operation, request, action);
    }

    /** Whether the second choice was made; a typo must not turn a dry run into a real import. */
    private static boolean oneOf(String parameter, String value, String first, String second) {
        if (value.equals(second)) return true;
        if (value.equals(first)) return false;
        throw new FlashApiException(ErrorCode.INVALID_PARAMETER, parameter, first + ", " + second);
    }
}
