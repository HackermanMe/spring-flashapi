package io.github.hackermanme.flashapi.audit;

import java.time.Instant;

/**
 * Published once a file has been imported, never for a dry run or a refused file.
 *
 * @param entity   entity name or dataset id
 * @param rowCount number of rows imported
 * @param actor    name of the authenticated user, null when the import is public
 * @param tenantId tenant of the request, null when the application is not multi-tenant
 */
public record FlashDataImportedEvent(String entity, int rowCount, String actor, String tenantId, Instant timestamp) {
}
