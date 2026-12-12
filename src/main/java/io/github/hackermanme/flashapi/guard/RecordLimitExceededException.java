package io.github.hackermanme.flashapi.guard;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;

/**
 * Thrown when a CREATE operation is rejected because the record count limit has been reached.
 */
public class RecordLimitExceededException extends FlashApiException {

    private final String entityName;
    private final long limit;

    public RecordLimitExceededException(String entityName, long limit) {
        super(ErrorCode.RECORD_LIMIT_EXCEEDED, entityName, limit);
        with("entity", entityName).with("limit", limit);
        this.entityName = entityName;
        this.limit = limit;
    }

    public String getEntityName() {
        return entityName;
    }

    public long getLimit() {
        return limit;
    }
}
