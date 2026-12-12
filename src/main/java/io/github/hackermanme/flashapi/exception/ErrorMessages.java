package io.github.hackermanme.flashapi.exception;

import io.github.hackermanme.flashapi.guard.RecordLimitExceededException;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;

import java.sql.SQLException;
import java.util.Locale;

/** What a client may be told about a failure: never SQL, class names or other internals. */
public final class ErrorMessages {

    private static final Logger log = LoggerFactory.getLogger(ErrorMessages.class);

    private ErrorMessages() {}

    public static String of(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IllegalArgumentException || cause instanceof SecurityException
                    || cause instanceof OwnershipException || cause instanceof RecordLimitExceededException
                    || cause instanceof EntityNotFoundException) {
                if (cause.getMessage() != null) return cause.getMessage();
            } else if (cause instanceof SQLException || cause instanceof DataAccessException
                    || cause instanceof PersistenceException) {
                return dataIntegrity(failure);
            }
        }
        log.error("FlashAPI: unexpected failure", failure);
        return "Internal error";
    }

    public static String dataIntegrity(Throwable failure) {
        Throwable root = NestedExceptionUtils.getMostSpecificCause(failure);
        String message = String.valueOf(root.getMessage()).toLowerCase(Locale.ROOT);
        if (message.contains("unique") || message.contains("duplicate")) {
            return "Duplicate value violates unique constraint";
        }
        if (message.contains("foreign key") || message.contains("referential integrity")) {
            return "Referenced entity does not exist or is in use";
        }
        if (message.contains("not null") || message.contains("not-null")) {
            return "Required field cannot be null";
        }
        log.warn("FlashAPI: data refused by the database", failure);
        return "Data integrity violation";
    }
}
