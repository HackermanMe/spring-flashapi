package io.github.hackermanme.flashapi.service;

import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashWriteOnly;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.ManyToOneDescriptor;
import jakarta.persistence.Lob;
import org.springframework.util.ClassUtils;

import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Figures asked about the records of a list: how many, their sum, average, smallest and largest, per group.
 *
 * @param group      name of the group, null for one row about everything
 * @param relation   the relation whose key is the group, null for an attribute
 * @param unit       how a date is cut, null for another type
 * @param order      what sorts the rows: 0 the group, 1 the count, then the metrics
 * @param latest     the most recent dates are kept, and given in the order of time
 */
public record StatsPlan(String group, ManyToOneDescriptor relation, Unit unit, List<Metric> metrics, int order,
                        boolean descending, boolean latest, int limit) {

    public static final int DEFAULT_GROUPS = 100;
    public static final int MAX_GROUPS = 1000;

    public enum Unit { YEAR, MONTH, DAY }

    public enum Function { SUM, AVG, MIN, MAX }

    public record Metric(Function function, FieldMetadata field) {
        String functionName() {
            return function.name().toLowerCase(Locale.ROOT);
        }

        String name() {
            return functionName() + ":" + field.name();
        }
    }

    /**
     * Takes its own parameters out of {@code params}: what is left are the filters.
     *
     * @throws FlashApiException for a name that is not a visible attribute of the right type
     */
    public static StatsPlan take(EntityMetadata meta, Map<String, String> params) {
        String asked = taken(params, "groupBy");
        int colon = asked.indexOf(':');
        String name = colon < 0 ? asked : asked.substring(0, colon);
        SortedSet<String> groupable = groupable(meta);
        if (!asked.isEmpty() && !groupable.contains(name)) throw refuse("groupBy", groupable);
        FieldMetadata field = meta.fieldsByName().get(name);
        Unit unit = field != null && isDate(field.type()) ? Unit.DAY : null;
        if (colon >= 0) {
            List<String> units = Arrays.stream(Unit.values()).map(u -> name + ":" + u.name().toLowerCase(Locale.ROOT)).toList();
            if (unit == null) throw refuse("groupBy", List.of(name));
            if (!units.contains(asked)) throw refuse("groupBy", units);
            unit = Unit.values()[units.indexOf(asked)];
        }

        List<Metric> metrics = metrics(meta, taken(params, "metrics"));
        List<String> sorts = new ArrayList<>(List.of("group", "count"));
        metrics.forEach(metric -> sorts.add(metric.name()));
        String[] sort = taken(params, "sort").split(",", 2);
        boolean sorted = !sort[0].isBlank();
        int order = sorted ? sorts.indexOf(sort[0].trim()) : unit != null ? 0 : 1;
        if (order < 0 || sorted && order == 0 && name.isEmpty()) {
            throw new FlashApiException(ErrorCode.UNSUPPORTED_SORT, sort[0].trim());
        }
        return new StatsPlan(name.isEmpty() ? null : name, field == null ? meta.manyToOneByFkName().get(name) : null, unit, metrics, order,
                !sorted || sort.length > 1 && "desc".equalsIgnoreCase(sort[1].trim()), !sorted && unit != null,
                limit(taken(params, "size")));
    }

    private static String taken(Map<String, String> params, String name) {
        String value = params.remove(name);
        return value == null ? "" : value.trim();
    }

    private static int limit(String size) {
        try {
            return size.isEmpty() ? DEFAULT_GROUPS : Math.clamp(Integer.parseInt(size), 1, MAX_GROUPS);
        } catch (NumberFormatException e) {
            return DEFAULT_GROUPS;
        }
    }

    private static List<Metric> metrics(EntityMetadata meta, String asked) {
        SortedSet<String> measurable = measurable(meta);
        List<Metric> metrics = new ArrayList<>();
        for (String part : asked.split(",")) {
            part = part.trim();
            if (part.isEmpty() || "count".equals(part)) continue; // the count is always there
            int colon = part.indexOf(':');
            String function = part.substring(0, Math.max(colon, 0));
            String name = part.substring(colon + 1);
            Metric metric = Arrays.stream(Function.values()).filter(f -> f.name().toLowerCase(Locale.ROOT).equals(function))
                    .filter(f -> measurable.contains(name)).findFirst()
                    .map(f -> new Metric(f, meta.fieldsByName().get(name)))
                    .orElseThrow(() -> refuse("metrics", metricNames(meta)));
            if (!metrics.contains(metric)) metrics.add(metric);
        }
        return metrics;
    }

    private static FlashApiException refuse(String parameter, Collection<String> available) {
        return new FlashApiException(ErrorCode.INVALID_PARAMETER, parameter, String.join(", ", available));
    }

    /** What the records can be grouped by, the keys of the relations (categoryId) included. */
    public static SortedSet<String> groupable(EntityMetadata meta) {
        SortedSet<String> names = new TreeSet<>();
        for (FieldMetadata field : meta.visibleFields()) {
            Class<?> type = ClassUtils.resolvePrimitiveIfNecessary(field.type());
            if ((type == String.class || type == Boolean.class || type == UUID.class || type.isEnum()
                    || Number.class.isAssignableFrom(type) || isDate(type))
                    && !field.javaField().isAnnotationPresent(Lob.class)) {
                names.add(field.name());
            }
        }
        for (ManyToOneDescriptor relation : meta.manyToOneDescriptors()) {
            if (!relation.relationField().isAnnotationPresent(FlashHidden.class)
                    && !relation.relationField().isAnnotationPresent(FlashWriteOnly.class)
                    && ValueConverter.supports(relation.targetIdType())
                    && !meta.fieldsByName().containsKey(relation.fkFieldName())) {
                names.add(relation.fkFieldName());
            }
        }
        return names;
    }

    /** The numbers. A key is one as well, but its sum says nothing. */
    private static SortedSet<String> measurable(EntityMetadata meta) {
        SortedSet<String> names = new TreeSet<>();
        for (FieldMetadata field : meta.visibleFields()) {
            if (!field.primaryKey() && !meta.manyToOneByFkName().containsKey(field.name())
                    && Number.class.isAssignableFrom(ClassUtils.resolvePrimitiveIfNecessary(field.type()))) {
                names.add(field.name());
            }
        }
        return names;
    }

    /** sum:price, avg:price and so on. */
    public static List<String> metricNames(EntityMetadata meta) {
        return measurable(meta).stream().flatMap(name -> Arrays.stream(Function.values())
                .map(function -> function.name().toLowerCase(Locale.ROOT) + ":" + name)).toList();
    }

    private static boolean isDate(Class<?> type) {
        return Date.class.isAssignableFrom(type) && type != java.sql.Time.class
                || Temporal.class.isAssignableFrom(type) && type != java.time.LocalTime.class
                && type != java.time.OffsetTime.class;
    }
}
