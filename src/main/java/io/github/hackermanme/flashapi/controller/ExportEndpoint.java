package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.export.ExportDataset;
import io.github.hackermanme.flashapi.export.ExportFormat;
import io.github.hackermanme.flashapi.export.ExportHandler;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
    private final RequestGate gate;

    public ExportEndpoint(List<ExportDataset<?>> datasets, ExportHandler exportHandler,
                          SecurityEvaluator securityEvaluator, RequestGate gate) {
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
        this.gate = gate;
    }

    public ResponseEntity<?> export(HttpServletRequest request, HttpServletResponse response,
                                    @PathVariable("dataset") String id,
                                    @RequestParam Map<String, String> params) throws IOException {
        ExportDataset<?> dataset = datasets.get(id);
        if (dataset == null) throw new FlashApiException(ErrorCode.NOT_FOUND, id);
        return gate.pass(dataset.permission(), id, "export", request, () -> {
            Map<String, String> filters = new HashMap<>(params);
            ExportFormat format = ExportFormat.require(filters.remove("format"));
            if (!dataset.filters().containsAll(filters.keySet())) {
                throw new FlashApiException(ErrorCode.UNKNOWN_FILTER, new TreeSet<>(dataset.filters()));
            }
            return exportHandler.export(dataset, format, filters, securityEvaluator.currentActor(), response);
        });
    }
}
