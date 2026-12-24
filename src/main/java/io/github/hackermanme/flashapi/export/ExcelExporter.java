package io.github.hackermanme.flashapi.export;

import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Rows go to a temporary file as they come: only a window of them stays in memory. */
final class ExcelExporter {

    private static final int STREAMING_WINDOW = 100;
    private static final int MAX_WIDTH = 60;
    /** Beyond this, Excel rounds numbers: they are written as text. */
    private static final long MAX_EXACT = 1L << 53;
    /** Excel has no date before this year. */
    private static final int FIRST_YEAR = 1900;

    private ExcelExporter() {}

    static <T> void write(OutputStream out, ExportTable<T> table, Iterator<T> rows) throws IOException {
        // close() also deletes the temporary file
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(STREAMING_WINDOW)) {
            workbook.setCompressTempFiles(true);
            new Writer<>(workbook, table).write(rows);
            workbook.write(out);
        }
    }

    private static final class Writer<T> {

        private final SXSSFWorkbook workbook;
        private final ExportTable<T> table;
        private final List<ExportColumn<T>> columns;
        private final int[] widths;
        private final CellStyle header;
        private final Font bold;
        private final CellStyle[] plain;
        private final CellStyle[] strong;
        private final Map<String, CellStyle> dates = new HashMap<>();
        private SXSSFSheet sheet;
        private int sheets = 0;
        private int line;

        Writer(SXSSFWorkbook workbook, ExportTable<T> table) {
            this.workbook = workbook;
            this.table = table;
            this.columns = table.columns();
            this.widths = new int[columns.size()];
            this.header = headerStyle(workbook);
            this.plain = new CellStyle[columns.size()];
            this.strong = new CellStyle[columns.size()];
            this.bold = workbook.createFont();
            bold.setBold(true);
            for (int i = 0; i < columns.size(); i++) {
                plain[i] = cellStyle(workbook, columns.get(i).type());
                strong[i] = cellStyle(workbook, columns.get(i).type());
                strong[i].setFont(bold);
            }
        }

        void write(Iterator<T> rows) {
            var totals = new ExportTable.Totals<>(columns);
            openSheet();
            while (rows.hasNext()) {
                T item = rows.next();
                boolean emphasized = table.emphasized().test(item);
                Row row = nextRow();
                for (int i = 0; i < columns.size(); i++) {
                    Object value = table.texts().local(columns.get(i).value().apply(item));
                    totals.add(i, value);
                    String date = dateFormat(value);
                    set(row.createCell(i), value, date != null ? dateStyle(date, emphasized)
                            : emphasized ? strong[i] : plain[i]);
                    if (line <= STREAMING_WINDOW && value != null) fit(i, date != null ? date : value.toString());
                }
            }
            if (table.hasTotals()) writeTotals(totals);
            closeSheet();
        }

        private CellStyle dateStyle(String format, boolean emphasized) {
            return dates.computeIfAbsent(format + emphasized, key -> {
                CellStyle style = cellStyle(workbook, ExportColumn.Type.DATE);
                style.setDataFormat(workbook.createDataFormat().getFormat(format));
                if (emphasized) style.setFont(bold);
                return style;
            });
        }

        private void writeTotals(ExportTable.Totals<T> totals) {
            Row row = nextRow();
            for (int i = 0; i < columns.size(); i++) {
                BigDecimal sum = totals.of(i);
                set(row.createCell(i), sum == null && i == 0 ? table.texts().text("total") : sum, strong[i]);
            }
        }

        /** A sheet holds about a million rows: longer exports continue on the next one. */
        private Row nextRow() {
            if (line > SpreadsheetVersion.EXCEL2007.getLastRowIndex()) {
                closeSheet();
                openSheet();
            }
            return sheet.createRow(line++);
        }

        private void openSheet() {
            String suffix = ++sheets > 1 ? " " + sheets : "";
            String name = WorkbookUtil.createSafeSheetName(table.title());
            sheet = workbook.createSheet(name.substring(0, Math.min(name.length(), 31 - suffix.length())) + suffix);
            Row row = sheet.createRow(0);
            row.setHeightInPoints(22);
            for (int i = 0; i < columns.size(); i++) {
                set(row.createCell(i), table.headers().get(i), header);
                fit(i, table.headers().get(i));
            }
            sheet.createFreezePane(0, 1);
            line = 1;
        }

        private void closeSheet() {
            for (int i = 0; i < columns.size(); i++) {
                sheet.setColumnWidth(i, (Math.min(MAX_WIDTH, widths[i]) + 3) * 256);
            }
            sheet.setAutoFilter(new CellRangeAddress(0, 0, 0, columns.size() - 1));
        }

        private void fit(int column, String text) {
            widths[column] = Math.max(widths[column], text.length());
        }
    }

    /** How a date is shown, or null for any other value. */
    private static String dateFormat(Object value) {
        return switch (value) {
            case LocalDate d when d.getYear() >= FIRST_YEAR -> "yyyy-mm-dd";
            case LocalDateTime d when d.getYear() >= FIRST_YEAR -> "yyyy-mm-dd hh:mm:ss";
            case LocalTime t -> "hh:mm:ss";
            case null, default -> null;
        };
    }

    private static void set(Cell cell, Object value, CellStyle style) {
        cell.setCellStyle(style);
        switch (value) {
            case null -> cell.setBlank();
            case Long n when Math.abs(n) > MAX_EXACT -> cell.setCellValue(n.toString());
            case BigDecimal n when n.stripTrailingZeros().precision() > 15 -> cell.setCellValue(n.toPlainString());
            case Number n -> cell.setCellValue(n.doubleValue());
            case Boolean b -> cell.setCellValue(b);
            case LocalDate d when d.getYear() >= FIRST_YEAR -> cell.setCellValue(d);
            case LocalDateTime d when d.getYear() >= FIRST_YEAR -> cell.setCellValue(d);
            case LocalTime t -> cell.setCellValue(t.toSecondOfDay() / 86_400d);
            default -> {
                String text = value.toString();
                int longest = SpreadsheetVersion.EXCEL2007.getMaxTextLength(); // POI refuses more
                cell.setCellValue(text.length() > longest ? text.substring(0, longest) : text);
            }
        }
    }

    private static CellStyle headerStyle(Workbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        font.setFontHeightInPoints((short) 11);
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        borders(style, IndexedColors.BLACK);
        return style;
    }

    private static CellStyle cellStyle(Workbook workbook, ExportColumn.Type type) {
        CellStyle style = workbook.createCellStyle();
        if (type == ExportColumn.Type.AMOUNT) {
            style.setAlignment(HorizontalAlignment.RIGHT);
            style.setDataFormat(workbook.createDataFormat().getFormat("#,##0.00####"));
        } else {
            style.setAlignment(HorizontalAlignment.CENTER);
        }
        borders(style, IndexedColors.GREY_50_PERCENT);
        return style;
    }

    private static void borders(CellStyle style, IndexedColors color) {
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
        style.setTopBorderColor(color.getIndex());
        style.setBottomBorderColor(color.getIndex());
        style.setLeftBorderColor(color.getIndex());
        style.setRightBorderColor(color.getIndex());
    }
}
