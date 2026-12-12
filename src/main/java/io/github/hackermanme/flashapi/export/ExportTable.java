package io.github.hackermanme.flashapi.export;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Everything a writer needs besides the rows. */
record ExportTable<T>(String id, String title, List<ExportColumn<T>> columns, List<String> headers,
                      Map<String, String> filters, Predicate<? super T> emphasized,
                      String templatePath, ExportTexts texts, Branding branding) {

    boolean hasTotals() {
        return columns.stream().anyMatch(ExportColumn::totaled);
    }

    /** Sums the totaled columns while rows go by. */
    static final class Totals<T> {

        private final List<ExportColumn<T>> columns;
        private final BigDecimal[] sums;

        Totals(List<ExportColumn<T>> columns) {
            this.columns = columns;
            this.sums = new BigDecimal[columns.size()];
            java.util.Arrays.fill(sums, BigDecimal.ZERO);
        }

        void add(int column, Object value) {
            if (columns.get(column).totaled() && value instanceof Number number) {
                sums[column] = sums[column].add(new BigDecimal(number.toString()));
            }
        }

        /** Null for a column without total. */
        BigDecimal of(int column) {
            return columns.get(column).totaled() ? sums[column] : null;
        }
    }
}
