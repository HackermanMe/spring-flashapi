package io.github.hackermanme.flashapi.export;

import net.sf.jasperreports.engine.*;
import net.sf.jasperreports.engine.design.*;
import net.sf.jasperreports.engine.export.JRPdfExporter;
import net.sf.jasperreports.engine.fill.JRSwapFileVirtualizer;
import net.sf.jasperreports.engine.type.*;
import net.sf.jasperreports.engine.util.JRSwapFile;
import net.sf.jasperreports.export.SimpleExporterInput;
import net.sf.jasperreports.export.SimpleOutputStreamExporterOutput;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/** Pages are swapped to a temporary file once laid out, so long documents do not fill the memory. */
final class PdfExporter {

    private static final int PAGES_IN_MEMORY = 20;
    private static final int MARGIN = 20;
    private static final int PORTRAIT_WIDTH = 595 - 2 * MARGIN;
    private static final int MIN_COLUMN = 50;

    private PdfExporter() {}

    static <T> void write(OutputStream out, ExportTable<T> table, Iterator<T> rows, LongSupplier count)
            throws IOException {
        JRSwapFileVirtualizer virtualizer = new JRSwapFileVirtualizer(PAGES_IN_MEMORY,
                new JRSwapFile(System.getProperty("java.io.tmpdir"), 4096, 100), true);
        try {
            Map<String, Object> params = new HashMap<>();
            params.put(JRParameter.REPORT_VIRTUALIZER, virtualizer);
            params.put(JRParameter.REPORT_LOCALE, table.texts().locale());
            params.put("ENTITY_NAME", table.title());

            JasperPrint print;
            JasperReport template = customTemplate(table.templatePath());
            if (template != null) {
                params.put("RECORD_COUNT", Math.toIntExact(count.getAsLong()));
                params.put("BRANDING", table.branding());
                print = JasperFillManager.fillReport(template, params, new RawRows<>(table.columns(), rows));
            } else {
                print = new Layout<>(table).fill(params, rows);
            }

            JRPdfExporter exporter = new JRPdfExporter();
            exporter.setExporterInput(new SimpleExporterInput(print));
            exporter.setExporterOutput(new SimpleOutputStreamExporterOutput(out));
            exporter.exportReport();
        } catch (JRException e) {
            throw new IOException("PDF export failed for " + table.title(), e);
        } finally {
            virtualizer.cleanup();
        }
    }

    private static JasperReport customTemplate(String path) throws JRException, IOException {
        if (path == null) return null;
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(path)) {
            return in == null ? null : JasperCompileManager.compileReport(in);
        }
    }

    /** Feeds Jasper one row at a time. */
    private abstract static class Rows<T> implements JRDataSource {

        final Map<String, Object> values = new HashMap<>();
        private final Iterator<T> rows;

        Rows(Iterator<T> rows) {
            this.rows = rows;
        }

        abstract void load(T row);

        @Override
        public boolean next() {
            if (!rows.hasNext()) return false;
            load(rows.next());
            return true;
        }

        @Override
        public Object getFieldValue(JRField field) {
            String description = field.getDescription();
            return values.get(values.containsKey(description) ? description : field.getName());
        }
    }

    /** Custom templates get the raw values, under the column names. */
    private static final class RawRows<T> extends Rows<T> {

        private final List<ExportColumn<T>> columns;

        RawRows(List<ExportColumn<T>> columns, Iterator<T> rows) {
            super(rows);
            this.columns = columns;
        }

        @Override
        void load(T row) {
            for (ExportColumn<T> column : columns) {
                values.put(column.name(), column.value().apply(row));
            }
        }
    }

    /** The generated document: identity, title, filters, table, totals, signatures, page numbers. */
    private static final class Layout<T> {

        private final ExportTable<T> table;
        private final List<ExportColumn<T>> columns;
        private final JasperDesign design = new JasperDesign();
        private final int columnWidth;
        private final int width;

        Layout(ExportTable<T> table) {
            this.table = table;
            this.columns = table.columns();
            this.columnWidth = Math.max(MIN_COLUMN, PORTRAIT_WIDTH / columns.size());
            this.width = Math.max(PORTRAIT_WIDTH, columnWidth * columns.size()); // widen rather than cut columns off
        }

        JasperPrint fill(Map<String, Object> params, Iterator<T> rows) throws JRException {
            ExportTexts texts = table.texts();
            var totals = new ExportTable.Totals<>(columns);
            params.put("PAGE", texts.text("page"));
            params.put("TOTALS", (IntFunction<String>) i -> totals.of(i) == null
                    ? (i == 0 ? texts.text("total") : "")
                    : texts.format(totals.of(i), ExportColumn.Type.AMOUNT));
            if (table.branding().logo() != null) {
                params.put("LOGO", new ByteArrayInputStream(table.branding().logo()));
            }
            return JasperFillManager.fillReport(compile(), params, new Rows<>(rows) {
                @Override
                void load(T row) {
                    values.put("emphasized", table.emphasized().test(row));
                    for (int i = 0; i < columns.size(); i++) {
                        Object value = columns.get(i).value().apply(row);
                        totals.add(i, value);
                        values.put("c" + i, texts.format(value, columns.get(i).type()));
                    }
                }
            });
        }

        private JasperReport compile() throws JRException {
            design.setName("flashapi_export");
            design.setPageWidth(width + 2 * MARGIN);
            design.setPageHeight(842);
            design.setColumnWidth(width);
            design.setLeftMargin(MARGIN);
            design.setRightMargin(MARGIN);
            design.setTopMargin(30);
            design.setBottomMargin(20);
            design.setWhenNoDataType(WhenNoDataTypeEnum.ALL_SECTIONS_NO_DETAIL);
            for (int i = 0; i < columns.size(); i++) declareField("c" + i, String.class);
            declareField("emphasized", Boolean.class);
            declareParameter("TOTALS", IntFunction.class);
            declareParameter("PAGE", String.class);
            declareParameter("LOGO", InputStream.class);

            design.setTitle(title());
            design.setColumnHeader(columnHeader());
            ((JRDesignSection) design.getDetailSection()).addBand(detail());
            design.setSummary(summary());
            design.setPageFooter(pageFooter());
            return JasperCompileManager.compileReport(design);
        }

        private JRDesignBand title() {
            Branding branding = table.branding();
            JRDesignBand band = new JRDesignBand();
            int y = 0;
            int textX = 0;
            if (branding.logo() != null) {
                JRDesignImage logo = new JRDesignImage(design);
                place(logo, 0, 0, 100, 50);
                logo.setExpression(new JRDesignExpression("$P{LOGO}"));
                logo.setScaleImage(ScaleImageEnum.RETAIN_SHAPE);
                logo.setOnErrorType(OnErrorTypeEnum.BLANK);
                band.addElement(logo);
                textX = 110;
            }
            if (branding.legalName() != null) {
                JRDesignStaticText name = text(branding.legalName(), textX, y, width - textX, 16, 12f);
                bold(name);
                band.addElement(name);
                y += 16;
            }
            for (String line : branding.details()) {
                band.addElement(text(line, textX, y, width - textX, 12, 8f));
                y += 12;
            }
            if (branding.logo() != null) y = Math.max(y, 50);
            if (y > 0) y += 10;

            JRDesignStaticText title = text(table.title(), 0, y, width, 22, 15f);
            bold(title);
            band.addElement(title);
            y += 22;
            band.addElement(text(table.texts().text("generated", table.texts().now()), 0, y, width, 12, 8f));
            y += 12;
            if (!table.filters().isEmpty()) {
                String filters = new TreeMap<>(table.filters()).entrySet().stream()
                        .map(filter -> filter.getKey() + " = " + filter.getValue())
                        .collect(Collectors.joining(", "));
                band.addElement(text(table.texts().text("filters", filters), 0, y, width, 24, 8f));
                y += 24;
            }
            band.setHeight(y + 8);
            return band;
        }

        private JRDesignBand columnHeader() {
            JRDesignBand band = new JRDesignBand();
            band.setHeight(24);
            for (int i = 0; i < columns.size(); i++) {
                JRDesignStaticText label = text(table.headers().get(i), i * columnWidth, 0, columnWidth, 24, 9f);
                label.setHorizontalTextAlign(align(i));
                bold(label);
                label.setMode(ModeEnum.OPAQUE);
                label.setBackcolor(new Color(0xE9, 0xEC, 0xEF));
                frame(label.getLineBox(), 0.5f);
                band.addElement(label);
            }
            return band;
        }

        private JRDesignBand detail() throws JRException {
            JRDesignConditionalStyle strong = new JRDesignConditionalStyle();
            strong.setConditionExpression(new JRDesignExpression("$F{emphasized}"));
            strong.setBold(Boolean.TRUE);
            strong.setPdfFontName("Helvetica-Bold");
            JRDesignStyle style = new JRDesignStyle();
            style.setName("row");
            style.addConditionalStyle(strong);
            design.addStyle(style);

            JRDesignBand band = new JRDesignBand();
            band.setHeight(18);
            for (int i = 0; i < columns.size(); i++) {
                JRDesignTextField cell = field("$F{c" + i + "}", i * columnWidth, 0, columnWidth, 18, 9f);
                cell.setStyle(style);
                cell.setHorizontalTextAlign(align(i));
                // long values make the row taller instead of being cut
                cell.setTextAdjust(TextAdjustEnum.STRETCH_HEIGHT);
                cell.setStretchType(StretchTypeEnum.CONTAINER_HEIGHT);
                frame(cell.getLineBox(), 0.25f);
                band.addElement(cell);
            }
            return band;
        }

        private JRDesignBand summary() {
            JRDesignBand band = new JRDesignBand();
            JRDesignStaticText empty = text(table.texts().text("empty"), 0, 0, width, 24, 10f);
            empty.setHorizontalTextAlign(HorizontalTextAlignEnum.CENTER);
            empty.setPrintWhenExpression(new JRDesignExpression("$V{REPORT_COUNT} == 0"));
            band.addElement(empty);

            if (table.hasTotals()) {
                for (int i = 0; i < columns.size(); i++) {
                    JRDesignTextField total = field("(String) $P{TOTALS}.apply(" + i + ")",
                            i * columnWidth, 0, columnWidth, 18, 9f);
                    total.setHorizontalTextAlign(align(i));
                    bold(total);
                    total.setPrintWhenExpression(new JRDesignExpression("$V{REPORT_COUNT} > 0"));
                    frame(total.getLineBox(), 0.5f);
                    band.addElement(total);
                }
            }

            int height = 24;
            List<String> signatories = table.branding().signatories();
            for (int i = 0; i < signatories.size(); i++) {
                int blockWidth = width / signatories.size();
                band.addElement(text(signatories.get(i), i * blockWidth, 40, blockWidth - 10, 14, 9f));
                height = 110; // room to sign under each name
            }
            band.setHeight(height);
            return band;
        }

        private JRDesignBand pageFooter() {
            JRDesignBand band = new JRDesignBand();
            band.setHeight(20);
            if (table.branding().footerNote() != null) {
                band.addElement(text(table.branding().footerNote(), 0, 6, width - 90, 12, 7f));
            }
            JRDesignTextField number = field("$P{PAGE} + \" \" + $V{PAGE_NUMBER} + \" /\"",
                    width - 90, 6, 60, 12, 7f);
            number.setHorizontalTextAlign(HorizontalTextAlignEnum.RIGHT);
            band.addElement(number);
            JRDesignTextField last = field("String.valueOf($V{PAGE_NUMBER})", width - 27, 6, 27, 12, 7f);
            last.setEvaluationTime(EvaluationTimeEnum.REPORT);
            band.addElement(last);
            return band;
        }

        private HorizontalTextAlignEnum align(int column) {
            return switch (columns.get(column).type()) {
                case AMOUNT -> HorizontalTextAlignEnum.RIGHT;
                case TEXT -> HorizontalTextAlignEnum.LEFT;
                default -> HorizontalTextAlignEnum.CENTER;
            };
        }

        private static JRDesignStaticText text(String value, int x, int y, int width, int height, float size) {
            JRDesignStaticText text = new JRDesignStaticText();
            place(text, x, y, width, height);
            text.setText(value);
            text.setFontSize(size);
            text.setVerticalTextAlign(VerticalTextAlignEnum.MIDDLE);
            return text;
        }

        private static JRDesignTextField field(String expression, int x, int y, int width, int height, float size) {
            JRDesignTextField field = new JRDesignTextField();
            place(field, x, y, width, height);
            field.setExpression(new JRDesignExpression(expression));
            field.setFontSize(size);
            field.setVerticalTextAlign(VerticalTextAlignEnum.MIDDLE);
            field.setBlankWhenNull(true);
            return field;
        }

        /** The PDF standard fonts have one name per weight. */
        private static void bold(JRFont font) {
            font.setBold(Boolean.TRUE);
            font.setPdfFontName("Helvetica-Bold");
        }

        private static void place(JRDesignElement element, int x, int y, int width, int height) {
            element.setX(x);
            element.setY(y);
            element.setWidth(width);
            element.setHeight(height);
        }

        private static void frame(JRLineBox box, float lineWidth) {
            box.getPen().setLineWidth(lineWidth);
            box.getPen().setLineColor(Color.GRAY);
            box.setPadding(3);
        }

        private void declareField(String name, Class<?> type) throws JRException {
            JRDesignField field = new JRDesignField();
            field.setName(name);
            field.setValueClass(type);
            design.addField(field);
        }

        private void declareParameter(String name, Class<?> type) throws JRException {
            JRDesignParameter parameter = new JRDesignParameter();
            parameter.setName(name);
            parameter.setValueClass(type);
            design.addParameter(parameter);
        }
    }
}
