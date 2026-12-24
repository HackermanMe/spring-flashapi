package io.github.hackermanme.flashapi.exception;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** A request FlashAPI refuses, for a reason the client may know. */
public class FlashApiException extends RuntimeException {

    private final ErrorCode code;
    private final String[] args;
    private final Map<String, Object> properties = new LinkedHashMap<>();
    private final Map<String, FlashApiException> fields = new LinkedHashMap<>();
    private String field;

    /** @param args what the text of the code refers to */
    public FlashApiException(ErrorCode code, Object... args) {
        this.code = code;
        // as text: a number would be formatted, and 1234 is also an id
        this.args = Arrays.stream(args).map(String::valueOf).toArray(String[]::new);
    }

    /** Adds a member to the response. */
    public FlashApiException with(String property, Object value) {
        properties.put(property, value);
        return this;
    }

    /** Names the field the error is about. */
    public FlashApiException on(String field) {
        this.field = field;
        return this;
    }

    /** Says why one field is refused, when several may be. */
    public FlashApiException refuse(String field, ErrorCode why, Object... args) {
        fields.put(field, new FlashApiException(why, args));
        return this;
    }

    public ErrorCode code() {
        return code;
    }

    String[] args() {
        return args;
    }

    Map<String, Object> properties() {
        return properties;
    }

    String field() {
        return field;
    }

    /** Whether {@link #refuse} was called. */
    public boolean namesFields() {
        return !fields.isEmpty();
    }

    Map<String, FlashApiException> fields() {
        return fields;
    }

    /** In English, for the logs: {@link ErrorMessages} writes what the client reads. */
    @Override
    public String getMessage() {
        return ErrorMessages.builtIn(code, Locale.ENGLISH, args);
    }
}
