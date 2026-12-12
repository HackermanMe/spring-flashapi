package io.github.hackermanme.flashapi.dataimport;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.service.ValueConverter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Locale;

import static org.springframework.util.ClassUtils.resolvePrimitiveIfNecessary;

/** Turns what a reader found in a cell into the type of its column, or explains why it cannot. */
final class Cells {

    /** Day 0 of Excel dates. Off by one before March 1900, and for files in the old Mac calendar. */
    private static final LocalDate EXCEL_EPOCH = LocalDate.of(1899, 12, 30);
    private static final int SECONDS_PER_DAY = 86_400;

    private Cells() {}

    static Object convert(Object cell, Class<?> declaredType) {
        Class<?> type = resolvePrimitiveIfNecessary(declaredType);
        if (cell instanceof Double number) {
            LocalDateTime moment = EXCEL_EPOCH.atStartOfDay().plusSeconds(Math.round(number * SECONDS_PER_DAY));
            if (type == LocalDate.class) return moment.toLocalDate();
            if (type == LocalDateTime.class) return moment;
            if (type == LocalTime.class) return moment.toLocalTime();
        }
        if (type.isInstance(cell) && !(cell instanceof String)) return cell;

        String text = cell instanceof Double number
                ? BigDecimal.valueOf(number).stripTrailingZeros().toPlainString() : cell.toString();
        if (type == String.class) return text.isEmpty() ? null : text;
        text = text.trim();
        if (text.isEmpty()) return null;
        if (type == Boolean.class) return bool(text);
        return ValueConverter.convert(text, type);
    }

    /** Excel translates booleans when it saves a CSV file: French is the other language of this library. */
    private static Boolean bool(String text) {
        return switch (text.toLowerCase(Locale.ROOT)) {
            case "true", "vrai", "1" -> true;
            case "false", "faux", "0" -> false;
            default -> throw new FlashApiException(ErrorCode.INVALID_BOOLEAN);
        };
    }
}
