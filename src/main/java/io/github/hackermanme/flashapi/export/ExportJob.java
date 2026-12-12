package io.github.hackermanme.flashapi.export;

import java.time.Instant;

/**
 * An export produced in the background.
 *
 * @param name       entity name or dataset id
 * @param filename   name given to the file when it is downloaded
 * @param tenantId   null when the application is not multi-tenant
 * @param error      null unless the job failed
 * @param finishedAt null while the job runs
 */
public record ExportJob(String id, String owner, String tenantId, String name, ExportFormat format, String filename,
                        Status status, int rows, String error, Instant createdAt, Instant finishedAt) {

    public enum Status { RUNNING, DONE, FAILED }

    ExportJob done(int rows) {
        return new ExportJob(id, owner, tenantId, name, format, filename, Status.DONE, rows, null,
                createdAt, Instant.now());
    }

    ExportJob failed(String error) {
        return new ExportJob(id, owner, tenantId, name, format, filename, Status.FAILED, rows, error,
                createdAt, Instant.now());
    }
}
