package io.github.hackermanme.flashapi.audit;

import java.time.Instant;
import java.util.Map;

/**
 * Published every time data leaves through an export. Listen to it with {@code @EventListener}
 * to store or forward the trace.
 *
 * @param actor    name of the authenticated user, null when the export is public
 * @param tenantId tenant of the request, null when the application is not multi-tenant
 * @param complete false when the export was interrupted after {@code rowCount} rows
 */
public record FlashDataExportedEvent(String entity, String format, Map<String, String> filters,
                                     int rowCount, String actor, String tenantId, Instant timestamp,
                                     boolean complete) {
}
