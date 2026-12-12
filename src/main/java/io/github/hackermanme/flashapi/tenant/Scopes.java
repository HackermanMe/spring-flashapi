package io.github.hackermanme.flashapi.tenant;

import java.util.Arrays;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/** The values of {@code @FlashEntity(scopeField)} a user may see and write. */
public record Scopes(boolean unrestricted, Set<String> values) {

    public static Scopes all() {
        return new Scopes(true, Set.of());
    }

    public static Scopes none() {
        return new Scopes(false, Set.of());
    }

    public static Scopes of(Collection<?> values) {
        return new Scopes(false, values.stream().map(String::valueOf).collect(Collectors.toUnmodifiableSet()));
    }

    public static Scopes of(String... values) {
        return of(Arrays.asList(values));
    }

    public boolean allows(Object value) {
        return unrestricted || value != null && values.contains(value.toString());
    }
}
