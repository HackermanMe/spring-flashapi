package io.github.hackermanme.flashapi.dataimport;

import io.github.hackermanme.flashapi.service.ValueConverter;

/** A column of an imported file; {@code type} is a string, number, boolean, date, UUID or enum. */
public record ImportColumn(String name, Class<?> type) {

    public ImportColumn {
        if (!ValueConverter.supports(type)) {
            throw new IllegalArgumentException("Column '" + name + "': cannot read a " + type.getName());
        }
    }
}
