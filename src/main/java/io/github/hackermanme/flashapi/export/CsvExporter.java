package io.github.hackermanme.flashapi.export;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;

/** Plain data: no totals, so that the file can be read back by a program. */
public final class CsvExporter {

    private CsvExporter() {}

    static <T> void write(OutputStream out, ExportTable<T> table, Iterator<T> rows) throws IOException {
        Writer writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), 1 << 16);
        // BOM for Excel UTF-8 recognition
        writer.write('﻿');
        writeLine(writer, table.headers());

        List<ExportColumn<T>> columns = table.columns();
        while (rows.hasNext()) {
            T row = rows.next();
            writeLine(writer, columns.stream().map(column -> cellText(column.value().apply(row))).toList());
        }
        writer.flush();
    }

    public static void writeLine(Writer writer, List<String> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) writer.write(',');
            writer.write(escapeCsv(cells.get(i)));
        }
        writer.write("\r\n");
    }

    public static String cellText(Object value) {
        if (value == null) return "";
        String text = value.toString();
        // spreadsheets execute text starting with these characters as a formula
        return !(value instanceof Number) && startsLikeFormula(text) ? "'" + text : text;
    }

    /** Leading quotes do not count, so that an import can tell the one added above from the user's. */
    public static boolean startsLikeFormula(String text) {
        int start = 0;
        while (start < text.length() && text.charAt(start) == '\'') start++;
        return start < text.length() && "=+-@\t\r".indexOf(text.charAt(start)) >= 0;
    }

    private static String escapeCsv(String value) {
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
