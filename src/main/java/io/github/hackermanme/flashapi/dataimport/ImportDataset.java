package io.github.hackermanme.flashapi.dataimport;

import java.util.List;
import java.util.Map;

/**
 * An import the generated one cannot do: several entities per row, updates, another system.
 * Declare it as a bean and it is served at {@code POST /api/imports/{id}}, with its template
 * at {@code GET /api/imports/{id}/template}.
 */
public interface ImportDataset {

    /** Used in the URL and the file name: letters, digits, dashes and underscores. */
    String id();

    /** Role or permission required, {@code authenticated}, or {@code permitAll}. */
    String permission();

    List<ImportColumn> columns();

    /**
     * Stores one row: the values of the columns present in the file, null for an empty cell.
     * Runs in a transaction, rolled back for a dry run or when a row of the file is refused:
     * nothing else (a mail, an HTTP call) is undone. Throw an {@link IllegalArgumentException}
     * to refuse the row: its message is shown to the user.
     */
    void importRow(Map<String, Object> row);
}
