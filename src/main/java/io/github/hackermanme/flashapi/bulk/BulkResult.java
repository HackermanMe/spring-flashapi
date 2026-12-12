package io.github.hackermanme.flashapi.bulk;

import io.github.hackermanme.flashapi.exception.ErrorMessages.Failure;
import java.util.Map;

public record BulkResult(
        int index,
        String status,
        Map<String, Object> data,
        Failure error
) {
    public static BulkResult success(int index, String status, Map<String, Object> data) {
        return new BulkResult(index, status, data, null);
    }

    public static BulkResult failure(int index, Failure error) {
        return new BulkResult(index, "error", null, error);
    }
}
