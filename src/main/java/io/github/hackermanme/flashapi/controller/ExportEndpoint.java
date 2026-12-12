package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.export.ExportDataset;
import io.github.hackermanme.flashapi.export.ExportFormat;
import io.github.hackermanme.flashapi.export.ExportHandler;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.security.SecurityResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Serves the application's {@link ExportDataset} beans. */
public final class ExportEndpoint {

    private final Map<String, ExportDataset<?>> datasets = new HashMap<>();
    private final ExportHandler exportHandler;
    private final SecurityEvaluator securityEvaluator;
    private final RequestPartition partition;
    private final boolean tenantRequired;

    public ExportEndpoint(List<ExportDataset<?>> datasets, ExportHandler exportHandler,
                          SecurityEvaluator securityEvaluator, RequestPartition partition, boolean tenantRequired) {
        for (ExportDataset<?> dataset : datasets) {
            String id = dataset.id();
            if (id == null || !id.matches("[A-Za-z0-9_-]+") || "jobs".equals(id)) {
                throw new IllegalStateException("FlashAPI: invalid export dataset id '" + id + "'");
            }
            if (dataset.permission() == null || dataset.permission().isBlank()) {
                throw new IllegalStateException("FlashAPI: export dataset '" + id + "' must declare a permission");
            }
            if (this.datasets.put(id, dataset) != null) {
                throw new IllegalStateException("FlashAPI: two export datasets are named '" + id + "'");
            }
        }
        this.exportHandler = exportHandler;
        this.securityEvaluator = securityEvaluator;
        this.partition = partition;
        this.tenantRequired = tenantRequired;
    }

    public ResponseEntity<?> export(HttpServletRequest request, HttpServletResponse response,
                                    @PathVariable("dataset") String id,
                                    @RequestParam Map<String, String> params) throws IOException {
        ExportDataset<?> dataset = datasets.get(id);
        if (dataset == null) return error(HttpStatus.NOT_FOUND, "Unknown export: " + id);
        try {
            if (!partition.enter(request, tenantRequired)) {
                return error(HttpStatus.BAD_REQUEST, "Tenant context required");
            }
            SecurityResult access = securityEvaluator.evaluateRoles(dataset.permission());
            if (access == SecurityResult.UNAUTHENTICATED) {
                return error(HttpStatus.UNAUTHORIZED, "Authentication required");
            }
            if (access == SecurityResult.FORBIDDEN) return error(HttpStatus.FORBIDDEN, "Access denied");

            Map<String, String> filters = new HashMap<>(params);
            ExportFormat format = ExportFormat.fromParam(filters.remove("format"));
            if (format == null) {
                return error(HttpStatus.BAD_REQUEST,
                        "Invalid or missing 'format' parameter. Supported: csv, xlsx, pdf");
            }
            if (!dataset.filters().containsAll(filters.keySet())) {
                return error(HttpStatus.BAD_REQUEST, "Unknown filter. Supported: " + new TreeSet<>(dataset.filters()));
            }
            return exportHandler.export(dataset, format, filters, securityEvaluator.currentActor(), response);
        } finally {
            partition.leave();
        }
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("status", status.value(), "error", message));
    }
}
