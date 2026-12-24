package io.github.hackermanme.flashapi.export;

import org.springframework.context.MessageSource;

import java.math.BigDecimal;
import java.text.MessageFormat;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.ResourceBundle;

/**
 * Labels and formats of a document in the reader's language. The application's own messages
 * win over the built-in ones (English and French).
 */
final class ExportTexts {

    private final MessageSource messages;
    private final ResourceBundle defaults;
    private final Locale locale;
    private final ZoneId zone;
    private final DateTimeFormatter date;
    private final DateTimeFormatter dateTime;

    ExportTexts(MessageSource messages, Locale locale, ZoneId zone) {
        this.messages = messages;
        this.locale = locale;
        this.zone = zone;
        this.defaults = ResourceBundle.getBundle("flashapi.export", locale,
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
        this.date = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale);
        this.dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale);
    }

    Locale locale() {
        return locale;
    }

    String text(String key, Object... args) {
        // asked without a default, which Spring would format a second time
        String own = messages.getMessage("flashapi.export." + key, args, null, locale);
        return own != null && !own.equals("flashapi.export." + key) ? own
                : new MessageFormat(defaults.getString(key), locale).format(args);
    }

    String label(String exportId, String column) {
        return messages.getMessage("flashapi." + exportId + "." + column, null, column, locale);
    }

    String now() {
        return format(Instant.now(), ExportColumn.Type.DATE);
    }

    String format(Object value, ExportColumn.Type type) {
        return switch (local(value)) {
            case null -> "";
            case Boolean b -> text(b ? "yes" : "no");
            case LocalDate d -> printable(date.format(d));
            case LocalDateTime d -> printable(dateTime.format(d));
            case Number n when type == ExportColumn.Type.AMOUNT -> amount(n);
            default -> value.toString();
        };
    }

    /** Dates without their zone, at the hour of the reader. Any other value as it is. */
    Object local(Object value) {
        return switch (value) {
            case null -> null;
            case Instant i -> LocalDateTime.ofInstant(i, zone);
            case OffsetDateTime d -> d.atZoneSameInstant(zone).toLocalDateTime();
            case ZonedDateTime d -> d.withZoneSameInstant(zone).toLocalDateTime();
            case java.sql.Date d -> d.toLocalDate();
            case java.sql.Time t -> t.toLocalTime();
            case java.util.Date d -> LocalDateTime.ofInstant(d.toInstant(), zone);
            default -> value;
        };
    }

    private String amount(Number number) {
        NumberFormat format = NumberFormat.getNumberInstance(locale);
        format.setMaximumFractionDigits(6);
        if (number instanceof BigDecimal decimal && decimal.scale() > 0) {
            format.setMaximumFractionDigits(decimal.scale());
            format.setMinimumFractionDigits(decimal.scale());
        }
        return printable(format.format(number));
    }

    /** The standard PDF fonts have no narrow no-break space, which French numbers use. */
    private static String printable(String text) {
        return text.replace(' ', ' ');
    }
}
