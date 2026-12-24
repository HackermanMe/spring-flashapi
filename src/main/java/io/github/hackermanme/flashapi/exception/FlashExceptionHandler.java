package io.github.hackermanme.flashapi.exception;

import jakarta.servlet.http.HttpServletRequest;
import io.github.hackermanme.flashapi.controller.AuditEndpoint;
import io.github.hackermanme.flashapi.controller.ExportEndpoint;
import io.github.hackermanme.flashapi.controller.ExportJobsEndpoint;
import io.github.hackermanme.flashapi.controller.FlashBulkEndpointHandler;
import io.github.hackermanme.flashapi.controller.FlashEndpointHandler;
import io.github.hackermanme.flashapi.controller.ImportEndpoint;
import io.github.hackermanme.flashapi.controller.McpEndpoint;
import io.github.hackermanme.flashapi.dashboard.DashboardController;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Exception handler scoped to FlashAPI handlers only.
 * Does not interfere with user-defined controllers or Spring's default error handling.
 */
@RestControllerAdvice(assignableTypes = {FlashEndpointHandler.class, FlashBulkEndpointHandler.class,
        ExportEndpoint.class, ExportJobsEndpoint.class, ImportEndpoint.class, AuditEndpoint.class,
        McpEndpoint.class, DashboardController.class})
@Order(Ordered.LOWEST_PRECEDENCE)
public class FlashExceptionHandler {

    private final ErrorMessages errors;

    public FlashExceptionHandler(ErrorMessages errors) {
        this.errors = errors;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handle(Exception failure, HttpServletRequest request) {
        return ResponseEntity.of(errors.problem(failure, request)).build();
    }
}
