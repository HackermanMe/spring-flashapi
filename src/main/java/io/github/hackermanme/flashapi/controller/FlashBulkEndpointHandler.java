package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.guard.FeatureGuardHandler;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;

import java.io.IOException;

public final class FlashBulkEndpointHandler {

    private final FlashController controller;
    private final String operation;
    private final RequestGate gate;
    private final FeatureGuardHandler featureGuardHandler;

    public FlashBulkEndpointHandler(FlashController controller, String operation,
                                    RequestGate gate, FeatureGuardHandler featureGuardHandler) {
        this.controller = controller;
        this.operation = operation;
        this.gate = gate;
        this.featureGuardHandler = featureGuardHandler;
    }

    public ResponseEntity<?> handle(
            HttpServletRequest request,
            HttpServletResponse response,
            @RequestBody(required = false) Object body) throws IOException {

        return gate.pass(controller.getMetadata(), toCrudOperation(operation), operation, request, response, () -> {
            if ("bulkCreate".equals(operation) && body instanceof java.util.List<?> items) {
                featureGuardHandler.checkLimit(controller.getMetadata(), request, items.size());
            }

            return switch (operation) {
                case "bulkCreate" -> controller.bulkCreate(body);
                case "bulkUpdate" -> controller.bulkUpdate(body);
                case "bulkDelete" -> controller.bulkDelete(body);
                default -> throw new IllegalStateException("Unknown operation: " + operation);
            };
        });
    }

    private CrudOperation toCrudOperation(String op) {
        return switch (op) {
            case "bulkCreate" -> CrudOperation.CREATE;
            case "bulkUpdate" -> CrudOperation.UPDATE;
            case "bulkDelete" -> CrudOperation.DELETE;
            default -> throw new IllegalStateException("Unknown operation: " + op);
        };
    }
}
