package io.github.hackermanme.flashapi.exception;

import java.net.URI;
import java.net.URISyntaxException;
import jakarta.servlet.http.HttpServletRequest;
import io.github.hackermanme.flashapi.observability.Correlation;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.MessageInterpolator;
import jakarta.validation.Validation;
import jakarta.validation.ValidationException;
import jakarta.validation.metadata.ConstraintDescriptor;
import org.hibernate.PropertyValueException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.util.ClassUtils;

import java.sql.SQLException;
import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ResourceBundle;

/**
 * What a client may be told about a failure, in its language: never SQL, class names or other
 * internals. The application's own messages win over the built-in ones (English and French).
 */
public final class ErrorMessages {

    private static final Logger log = LoggerFactory.getLogger(ErrorMessages.class);
    private static final boolean VALIDATION = ClassUtils.isPresent(
            "jakarta.validation.ConstraintViolationException", ErrorMessages.class.getClassLoader());

    private final MessageSource messages;

    public record FieldError(String field, String message) {}

    /** @param details the refused fields, empty when the failure is not about fields */
    public record Failure(ErrorCode code, String message, List<FieldError> details, Map<String, Object> properties) {

        private Failure(ErrorCode code, String message) {
            this(code, message, List.of(), Map.of());
        }
    }

    public ErrorMessages(MessageSource messages) {
        this.messages = messages;
    }

    public String text(ErrorCode code, Object... args) {
        Locale locale = LocaleContextHolder.getLocale();
        // asked without a default, which Spring would format a second time
        String own = messages.getMessage("flashapi.error." + code, args, null, locale);
        return own != null && !own.equals("flashapi.error." + code) ? own : builtIn(code, locale, args);
    }

    static String builtIn(ErrorCode code, Locale locale, Object... args) {
        ResourceBundle texts = ResourceBundle.getBundle("flashapi.errors", locale,
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
        return new MessageFormat(texts.getString(code.name()), locale).format(args);
    }

    public ProblemDetail problem(Throwable thrown, HttpServletRequest request) {
        Failure failure = explain(thrown);
        ProblemDetail problem = ProblemDetail.forStatus(failure.code().status());
        problem.setDetail(failure.message());
        // Spring only fills it itself up to version 6
        problem.setInstance(instance(request.getRequestURI()));
        problem.setProperty("code", failure.code());
        // the name this text had before 4.0
        problem.setProperty("error", failure.message());
        if (Correlation.current() != null) problem.setProperty("correlationId", Correlation.current());
        if (!failure.details().isEmpty()) problem.setProperty("details", failure.details());
        failure.properties().forEach(problem::setProperty);
        return problem;
    }

    private static URI instance(String path) {
        try {
            return new URI(path);
        } catch (URISyntaxException tolerated) {
            return null; // a server can be set to accept characters that a URI does not
        }
    }

    public Failure explain(Throwable thrown) {
        Failure known = recognize(thrown);
        if (known != null) return known;
        log.error("FlashAPI: unexpected failure", thrown);
        return new Failure(ErrorCode.INTERNAL_ERROR, text(ErrorCode.INTERNAL_ERROR));
    }

    /** The code the client receives, without logging the failure. */
    public ErrorCode code(Throwable thrown) {
        Failure known = recognize(thrown);
        return known != null ? known.code() : ErrorCode.INTERNAL_ERROR;
    }

    private Failure recognize(Throwable thrown) {
        for (Throwable cause = thrown; cause != null; cause = isWrapper(cause) ? cause.getCause() : null) {
            Failure known = known(cause);
            if (known != null) return known;
        }
        return null;
    }

    /** What transactions and persistence put around the real cause. Anything else is not to be trusted. */
    private static boolean isWrapper(Throwable failure) {
        return failure instanceof TransactionException || failure instanceof PersistenceException
                || failure instanceof DataAccessException && !(failure instanceof InvalidDataAccessApiUsageException);
    }

    private Failure known(Throwable failure) {
        if (failure instanceof FlashApiException refused) return refused(refused);
        if (VALIDATION && Violations.in(failure)) {
            return new Failure(ErrorCode.VALIDATION_FAILED, text(ErrorCode.VALIDATION_FAILED),
                    Violations.of(failure, messages), Map.of());
        }
        if (failure instanceof NumberFormatException) {
            return new Failure(ErrorCode.INVALID_NUMBER, text(ErrorCode.INVALID_NUMBER));
        }
        if (failure instanceof HttpMessageNotReadableException) {
            log.debug("FlashAPI: unreadable request body", failure);
            return new Failure(ErrorCode.MALFORMED_BODY, text(ErrorCode.MALFORMED_BODY));
        }
        if (failure instanceof IllegalArgumentException) return own(ErrorCode.INVALID_REQUEST, failure);
        if (failure instanceof SecurityException) return own(ErrorCode.ACCESS_DENIED, failure);
        if (failure instanceof EntityNotFoundException) {
            return failure.getMessage() == null
                    ? new Failure(ErrorCode.NOT_FOUND, text(ErrorCode.NOT_FOUND, "Entity"))
                    : own(ErrorCode.NOT_FOUND, failure);
        }
        // by name, because Spring Security is optional
        if (failure.getClass().getName().startsWith("org.springframework.security.")
                && failure.getClass().getSimpleName().endsWith("DeniedException")) {
            return new Failure(ErrorCode.ACCESS_DENIED, text(ErrorCode.ACCESS_DENIED));
        }
        if (failure instanceof OptimisticLockException || failure instanceof OptimisticLockingFailureException) {
            return new Failure(ErrorCode.CONCURRENT_UPDATE, text(ErrorCode.CONCURRENT_UPDATE));
        }
        if (failure instanceof DataIntegrityViolationException || failure instanceof PropertyValueException
                || failure instanceof SQLException sql && refusesData(sql)) {
            ErrorCode code = integrity(failure);
            return new Failure(code, text(code));
        }
        return null;
    }

    private Failure refused(FlashApiException failure) {
        String message = text(failure.code(), (Object[]) failure.args());
        List<FieldError> details = failure.field() != null ? List.of(new FieldError(failure.field(), message))
                : failure.fields().entrySet().stream().map(field -> new FieldError(field.getKey(),
                        text(field.getValue().code(), (Object[]) field.getValue().args()))).toList();
        return new Failure(failure.code(), message, details, failure.properties());
    }

    /** The application threw this itself: its message is meant to be read. */
    private Failure own(ErrorCode code, Throwable failure) {
        return new Failure(code, failure.getMessage() != null ? failure.getMessage() : text(code));
    }

    /** Invalid data (22) or a constraint (23), and not a database that is down. */
    private static boolean refusesData(SQLException failure) {
        String state = failure.getSQLState();
        return state != null && (state.startsWith("22") || state.startsWith("23"));
    }

    /** Why the database refused the data, or null when the failure is something else. */
    public static ErrorCode refusal(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PropertyValueException) return ErrorCode.VALUE_REQUIRED;
            if (cause instanceof SQLException sql) return refusesData(sql) ? integrity(sql) : null;
        }
        return null;
    }

    private static ErrorCode integrity(Throwable failure) {
        Throwable root = NestedExceptionUtils.getMostSpecificCause(failure);
        if (root instanceof SQLException sql) {
            // the message is in the language of the database, the codes are not
            switch (String.valueOf(sql.getSQLState())) {
                case "23505" -> { return ErrorCode.DUPLICATE_VALUE; }
                case "23503", "23506" -> { return ErrorCode.REFERENCE_CONFLICT; }
                case "23502" -> { return ErrorCode.VALUE_REQUIRED; }
                default -> { } // MySQL, Oracle and SQL Server say 23000 for all of them
            }
        }
        String message = String.valueOf(root.getMessage()).toLowerCase(Locale.ROOT);
        if (message.contains("unique") || message.contains("duplicate")) return ErrorCode.DUPLICATE_VALUE;
        if (message.contains("foreign key") || message.contains("referential integrity")) {
            return ErrorCode.REFERENCE_CONFLICT;
        }
        if (message.contains("not null") || message.contains("not-null") || message.contains("cannot be null")
                || message.contains("insert null")) return ErrorCode.VALUE_REQUIRED;
        log.warn("FlashAPI: data refused by the database", failure);
        return ErrorCode.DATA_CONFLICT;
    }

    /** Apart, because Bean Validation is optional. */
    private static final class Violations {

        static boolean in(Throwable failure) {
            return failure instanceof ConstraintViolationException;
        }

        static List<FieldError> of(Throwable failure, MessageSource messages) {
            Locale locale = LocaleContextHolder.getLocale();
            return ((ConstraintViolationException) failure).getConstraintViolations().stream()
                    .map(v -> new FieldError(v.getPropertyPath().toString(), message(v, messages, locale))).toList();
        }

        /** Hibernate validates in the language of the server: the text is written again for the reader. */
        private static String message(ConstraintViolation<?> violation, MessageSource messages, Locale locale) {
            String template = violation.getMessageTemplate();
            ConstraintDescriptor<?> constraint = violation.getConstraintDescriptor();
            // a message the application's validator built itself cannot be rebuilt
            if (Interpolation.DEFAULT == null || constraint == null
                    || !template.equals(constraint.getAttributes().get("message"))) {
                return violation.getMessage();
            }
            String key = template.startsWith("{") && template.endsWith("}")
                    ? template.substring(1, template.length() - 1) : null;
            String own = key == null ? null : messages.getMessage(key, null, null, locale);
            String text = Interpolation.DEFAULT.interpolate(own != null && !own.equals(key) ? own : template,
                    new MessageInterpolator.Context() {
                        @Override
                        public ConstraintDescriptor<?> getConstraintDescriptor() {
                            return constraint;
                        }

                        @Override
                        public Object getValidatedValue() {
                            return violation.getInvalidValue();
                        }

                        @Override
                        public <T> T unwrap(Class<T> type) {
                            throw new ValidationException("Not a " + type.getName());
                        }
                    }, locale);
            // a key only the application's validator knows: keep what it wrote
            return text.equals(template) ? violation.getMessage() : text;
        }
    }

    /** Apart, so that it is only created for a refused value: by then a validation provider is there. */
    private static final class Interpolation {

        static final MessageInterpolator DEFAULT = create();

        private static MessageInterpolator create() {
            try {
                return Validation.byDefaultProvider().configure().getDefaultMessageInterpolator();
            } catch (ValidationException e) {
                log.debug("FlashAPI: validation messages stay in the language of the server", e);
                return null;
            }
        }
    }
}
