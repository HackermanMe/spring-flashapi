package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.export.ExportHandler;
import io.github.hackermanme.flashapi.export.ExportJob;
import io.github.hackermanme.flashapi.export.ExportJobs;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.Map;
import java.util.function.Function;

/** Lets users follow and download their own background exports. */
public final class ExportJobsEndpoint {

    private final ExportJobs jobs;
    private final ExportHandler exportHandler;
    private final SecurityEvaluator securityEvaluator;
    private final RequestPartition partition;

    public ExportJobsEndpoint(ExportJobs jobs, ExportHandler exportHandler, SecurityEvaluator securityEvaluator,
                              RequestPartition partition) {
        this.jobs = jobs;
        this.exportHandler = exportHandler;
        this.securityEvaluator = securityEvaluator;
        this.partition = partition;
    }

    public ResponseEntity<?> list(HttpServletRequest request) {
        return asUser(request, user -> ResponseEntity.ok(Map.of("data",
                jobs.list(user, TenantContext.get()).stream().map(exportHandler::describe).toList())));
    }

    public ResponseEntity<?> get(HttpServletRequest request, @PathVariable("id") String id) {
        return withJob(request, id, job -> ResponseEntity.ok(exportHandler.describe(job)));
    }

    public ResponseEntity<?> download(HttpServletRequest request, @PathVariable("id") String id) {
        return withJob(request, id, job -> {
            if (job.status() != ExportJob.Status.DONE) {
                throw new FlashApiException(job.status() == ExportJob.Status.RUNNING
                        ? ErrorCode.EXPORT_NOT_READY : job.error());
            }
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_TYPE, job.format().contentType())
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            ContentDisposition.attachment().filename(job.filename()).build().toString())
                    .cacheControl(CacheControl.noStore())
                    .body(new FileSystemResource(jobs.dataFile(job)));
        });
    }

    private ResponseEntity<?> withJob(HttpServletRequest request, String id,
                                      Function<ExportJob, ResponseEntity<?>> answer) {
        return asUser(request, user -> jobs.find(id, user, TenantContext.get())
                .<ResponseEntity<?>>map(answer)
                .orElseThrow(() -> new FlashApiException(ErrorCode.NOT_FOUND, "Export")));
    }

    private ResponseEntity<?> asUser(HttpServletRequest request, Function<String, ResponseEntity<?>> answer) {
        try {
            partition.enter(request, false);
            String user = securityEvaluator.currentActor();
            if (user == null) throw new FlashApiException(ErrorCode.AUTHENTICATION_REQUIRED);
            return answer.apply(user);
        } finally {
            partition.leave();
        }
    }
}
