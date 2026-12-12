package io.github.hackermanme.flashapi.export;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;

import java.util.List;
import java.util.stream.Collectors;

public enum ExportFormat {

    CSV("text/csv; charset=UTF-8", "csv"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx"),
    PDF("application/pdf", "pdf");

    private final String contentType;
    private final String extension;

    ExportFormat(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    public String contentType() { return contentType; }
    public String extension() { return extension; }

    /** @param supported every format when empty */
    public static ExportFormat require(String param, ExportFormat... supported) {
        List<ExportFormat> formats = List.of(supported.length == 0 ? values() : supported);
        ExportFormat format = fromParam(param);
        if (format == null || !formats.contains(format)) {
            throw new FlashApiException(ErrorCode.INVALID_PARAMETER, "format",
                    formats.stream().map(ExportFormat::extension).collect(Collectors.joining(", ")));
        }
        return format;
    }

    public static ExportFormat fromParam(String param) {
        if (param == null || param.isBlank()) return null;
        try {
            return valueOf(param.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
