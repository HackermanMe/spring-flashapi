package io.github.hackermanme.flashapi.dataimport;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.apache.poi.openxml4j.exceptions.OpenXML4JException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStrings;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Reads the first sheet as a stream, because a small XLSX file can unfold into gigabytes.
 * Numbers come out as Double, dates included: only the column tells them apart.
 */
final class XlsxReader {

    private static final Logger log = LoggerFactory.getLogger(XlsxReader.class);
    private static final int MAX_COLUMNS = 16_384;
    private static final int MAX_LINES = 1_048_576;

    private XlsxReader() {}

    static void read(Path file, Consumer<List<Object>> rows) {
        try (OPCPackage workbook = OPCPackage.open(file.toFile(), PackageAccess.READ)) {
            SharedStrings strings = new ReadOnlySharedStringsTable(workbook);
            Iterator<InputStream> sheets = new XSSFReader(workbook).getSheetsData();
            try (InputStream sheet = sheets.next()) {
                XMLReader parser = XMLHelper.newXMLReader();
                parser.setContentHandler(new SheetHandler(strings, rows));
                parser.parse(new InputSource(sheet));
            }
        } catch (FlashApiException e) {
            throw e;
        } catch (IOException | OpenXML4JException | SAXException | ParserConfigurationException
                 | RuntimeException e) {
            log.debug("FlashAPI: unreadable workbook", e);
            throw new FlashApiException(ErrorCode.FILE_UNREADABLE);
        }
    }

    private static final class SheetHandler extends DefaultHandler {

        private final SharedStrings strings;
        private final Consumer<List<Object>> rows;
        private final StringBuilder text = new StringBuilder();
        private List<Object> cells;
        private int line = 0;
        private int column;
        private String type;
        private boolean inValue;

        SheetHandler(SharedStrings strings, Consumer<List<Object>> rows) {
            this.strings = strings;
            this.rows = rows;
        }

        @Override
        public void startElement(String uri, String name, String qualifiedName, Attributes attributes) {
            switch (name) {
                case "row" -> {
                    // rows left empty are absent from the file
                    String number = attributes.getValue("r");
                    int target = number == null ? line + 1 : Integer.parseInt(number);
                    if (target > MAX_LINES) throw new FlashApiException(ErrorCode.FILE_UNREADABLE);
                    while (++line < target) rows.accept(List.of());
                    cells = new ArrayList<>();
                }
                case "c" -> {
                    String reference = attributes.getValue("r");
                    column = reference == null ? cells.size() : columnOf(reference);
                    type = attributes.getValue("t");
                    text.setLength(0);
                }
                case "v", "t" -> inValue = true;
                default -> { }
            }
        }

        @Override
        public void characters(char[] chars, int start, int length) {
            if (inValue) text.append(chars, start, length);
        }

        @Override
        public void endElement(String uri, String name, String qualifiedName) {
            switch (name) {
                case "v", "t" -> inValue = false;
                case "c" -> {
                    while (cells.size() < column) cells.add("");
                    cells.add(value());
                }
                case "row" -> rows.accept(cells);
                default -> { }
            }
        }

        private Object value() {
            String raw = text.toString();
            if (raw.isEmpty()) return "";
            return switch (type == null ? "n" : type) {
                case "s" -> strings.getItemAt(Integer.parseInt(raw)).getString();
                case "b" -> "1".equals(raw);
                case "n" -> Double.valueOf(raw);
                default -> raw;
            };
        }

        /** "AB12" is column 27. */
        private static int columnOf(String reference) {
            int column = 0;
            for (int i = 0; i < reference.length() && Character.isLetter(reference.charAt(i)); i++) {
                column = column * 26 + reference.charAt(i) - 'A' + 1;
                if (column > MAX_COLUMNS) throw new FlashApiException(ErrorCode.FILE_UNREADABLE);
            }
            return column - 1;
        }
    }
}
