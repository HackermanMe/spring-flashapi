package io.github.hackermanme.flashapi.service;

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

    /** The text itself when the type is not supported. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Object convert(String value, Class<?> type) {
        if (type.isEnum()) return Enum.valueOf((Class<Enum>) type, value);
        Function<String, Object> converter = CONVERTERS.get(resolvePrimitiveIfNecessary(type));
        return converter == null ? value : converter.apply(value);
    }
}
