package io.github.hackermanme.flashapi.dataimport;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** RFC 4180, with the separators spreadsheets use: comma, semicolon or tab, guessed from the first line. */
final class CsvReader {

    private static final int HEADER_LIMIT = 1 << 16;

    private CsvReader() {}

    static void read(InputStream in, Consumer<List<Object>> rows) throws IOException {
        // a file in another encoding must not be stored with broken accents
        try (Reader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)))) {
            parse(reader, rows);
        } catch (CharacterCodingException e) {
            throw new FlashApiException(ErrorCode.FILE_NOT_UTF8);
        }
    }

    private static void parse(Reader in, Consumer<List<Object>> rows) throws IOException {
        char separator = guessSeparator(in);
        List<Object> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int c;
        while ((c = in.read()) != -1) {
            if (quoted) {
                if (c != '"') {
                    cell.append((char) c);
                } else if (!skip(in, '"')) {
                    quoted = false;
                } else {
                    cell.append('"');
                }
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == separator) {
                cells.add(text(cell));
            } else if (c == '\n' || c == '\r') {
                if (c == '\r') skip(in, '\n');
                cells.add(text(cell));
                rows.accept(cells);
                cells = new ArrayList<>();
            } else {
                cell.append((char) c);
            }
        }
        if (quoted) throw new FlashApiException(ErrorCode.FILE_UNREADABLE);
        if (!cell.isEmpty() || !cells.isEmpty()) {
            cells.add(text(cell));
            rows.accept(cells);
        }
    }

    private static char guessSeparator(Reader in) throws IOException {
        in.mark(HEADER_LIMIT);
        if (in.read() != '﻿') in.reset();
        in.mark(HEADER_LIMIT);
        int[] counts = new int[3];
        int c;
        for (int i = 1; i < HEADER_LIMIT && (c = in.read()) != -1 && c != '\n' && c != '\r'; i++) {
            int candidate = ",;\t".indexOf(c);
            if (candidate >= 0) counts[candidate]++;
        }
        in.reset();
        int best = counts[1] > counts[0] ? 1 : 0;
        return ",;\t".charAt(counts[2] > counts[best] ? 2 : best);
    }

    /** Consumes the next character if it is the expected one. */
    private static boolean skip(Reader in, char expected) throws IOException {
        in.mark(1);
        if (in.read() == expected) return true;
        in.reset();
        return false;
    }

    /** Exports put a quote before text that looks like a formula: take it off. */
    private static String text(StringBuilder cell) {
        String text = cell.toString();
        cell.setLength(0);
        return text.startsWith("'") && io.github.hackermanme.flashapi.export.CsvExporter.startsLikeFormula(text)
                ? text.substring(1) : text;
    }
}
