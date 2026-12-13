package io.github.hackermanme.flashapi.service;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import java.time.DateTimeException;
import java.time.temporal.Temporal;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.springframework.util.ClassUtils.resolvePrimitiveIfNecessary;

/** Reads the types an entity field can have from their text form. */
public final class ValueConverter {

    private static final Map<Class<?>, Function<String, Object>> CONVERTERS = Map.ofEntries(
            Map.entry(String.class, text -> text),
            Map.entry(Long.class, Long::parseLong),
            Map.entry(Integer.class, Integer::parseInt),
            Map.entry(Short.class, Short::parseShort),
            Map.entry(Double.class, Double::parseDouble),
            Map.entry(Float.class, Float::parseFloat),
            Map.entry(Boolean.class, Boolean::parseBoolean),
            Map.entry(BigDecimal.class, BigDecimal::new),
            Map.entry(BigInteger.class, BigInteger::new),
            Map.entry(UUID.class, UUID::fromString),
            Map.entry(LocalDate.class, LocalDate::parse),
            Map.entry(LocalDateTime.class, LocalDateTime::parse),
            Map.entry(LocalTime.class, LocalTime::parse),
            Map.entry(OffsetDateTime.class, OffsetDateTime::parse),
            Map.entry(ZonedDateTime.class, ZonedDateTime::parse),
            Map.entry(Instant.class, Instant::parse));

    private ValueConverter() {}

    public static boolean supports(Class<?> type) {
        return type.isEnum() || CONVERTERS.containsKey(resolvePrimitiveIfNecessary(type));
    }

    /** What identifies a record in the URLs: its primary key, or its lookup field. */
    public static Object identifier(EntityMetadata meta, Object id) {
        Class<?> type = meta.hasCustomLookupField() ? meta.lookupFieldType() : meta.idType();
        return resolvePrimitiveIfNecessary(type).isInstance(id) ? id : convert(String.valueOf(id), type);
    }

    /**
     * The text itself when the type is not supported.
     *
     * @throws FlashApiException telling what was expected
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Object convert(String value, Class<?> type) {
        Class<?> boxed = resolvePrimitiveIfNecessary(type);
        try {
            if (type.isEnum()) return Enum.valueOf((Class<Enum>) type, value);
            Function<String, Object> converter = CONVERTERS.get(boxed);
            return converter == null ? value : converter.apply(value);
        } catch (IllegalArgumentException | DateTimeException e) {
            throw refused(boxed);
        }
    }

    private static FlashApiException refused(Class<?> type) {
        if (type.isEnum()) {
            return new FlashApiException(ErrorCode.INVALID_CHOICE, Arrays.stream(type.getEnumConstants())
                    .map(constant -> ((Enum<?>) constant).name()).collect(Collectors.joining(", ")));
        }
        if (type == LocalDate.class) return new FlashApiException(ErrorCode.INVALID_DATE);
        if (type == LocalTime.class) return new FlashApiException(ErrorCode.INVALID_TIME);
        if (type == LocalDateTime.class) return new FlashApiException(ErrorCode.INVALID_DATE_TIME);
        if (Temporal.class.isAssignableFrom(type)) return new FlashApiException(ErrorCode.INVALID_INSTANT);
        return new FlashApiException(Number.class.isAssignableFrom(type)
                ? ErrorCode.INVALID_NUMBER : ErrorCode.INVALID_VALUE);
    }
}
