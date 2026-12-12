package io.github.hackermanme.flashapi.export;

import java.util.function.Function;

/**
 * A column of an export.
 *
 * @param name    shown as the header, unless a message {@code flashapi.<export id>.<name>} exists
 * @param type    drives alignment and number or date formats
 * @param totaled whether XLSX and PDF files end with the sum of the column
 */
public record ExportColumn<T>(String name, Type type, Function<? super T, ?> value, boolean totaled) {

    public enum Type { TEXT, CODE, AMOUNT, DATE, BOOLEAN }

    public static <T> ExportColumn<T> text(String name, Function<? super T, ?> value) {
        return new ExportColumn<>(name, Type.TEXT, value, false);
    }

    /** An identifier: never formatted as a number. */
    public static <T> ExportColumn<T> code(String name, Function<? super T, ?> value) {
        return new ExportColumn<>(name, Type.CODE, value, false);
    }

    public static <T> ExportColumn<T> amount(String name, Function<? super T, ? extends Number> value) {
        return new ExportColumn<>(name, Type.AMOUNT, value, false);
    }

    public static <T> ExportColumn<T> date(String name, Function<? super T, ?> value) {
        return new ExportColumn<>(name, Type.DATE, value, false);
    }

    public static <T> ExportColumn<T> bool(String name, Function<? super T, Boolean> value) {
        return new ExportColumn<>(name, Type.BOOLEAN, value, false);
    }

    public ExportColumn<T> withTotal() {
        if (type != Type.AMOUNT) throw new IllegalStateException("Only amounts can be totaled: " + name);
        return new ExportColumn<>(name, type, value, true);
    }
}
