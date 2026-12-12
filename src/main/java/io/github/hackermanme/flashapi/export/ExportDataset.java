package io.github.hackermanme.flashapi.export;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * A report that is not one entity: a join, a ledger, data from another system. Declare it as a
 * bean and it is served at {@code GET /api/exports/{id}?format=csv|xlsx|pdf}.
 *
 * <p>FlashAPI cannot filter these rows itself: restrict them to the current
 * {@link io.github.hackermanme.flashapi.tenant.TenantContext tenant} and
 * {@link io.github.hackermanme.flashapi.tenant.ScopeContext data scope}.
 *
 * @param <T> the row type
 */
public interface ExportDataset<T> {

    /** Used in the URL and the file name: letters, digits, dashes and underscores. */
    String id();

    String title();

    /** Role or permission required, {@code authenticated}, or {@code permitAll}. */
    String permission();

    List<ExportColumn<T>> columns();

    /** Request parameters passed to {@link #rows} and {@link #count}; any other one is refused. */
    default Set<String> filters() {
        return Set.of();
    }

    /** Number of rows, used to decide whether to export in the background. */
    long count(Map<String, String> filters);

    /** Read lazily, inside a read-only transaction, and closed afterwards. */
    Stream<T> rows(Map<String, String> filters);

    /** Rows to bring out in XLSX and PDF files, such as subtotals. */
    default boolean emphasized(T row) {
        return false;
    }
}
