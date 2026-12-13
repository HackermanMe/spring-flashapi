package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.guard.FeatureGuardHandler;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.service.ValueConverter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.Map;

/**
 * Bridge between Spring MVC's handler infrastructure and FlashController.
 * Each instance is bound to a single operation on a single entity.
 * Spring MVC resolves method arguments via annotations on handle().
 */
public final class FlashEndpointHandler {

    private final FlashController controller;
    private final String operation;
    private final RequestGate gate;
    private final FeatureGuardHandler featureGuardHandler;

    public FlashEndpointHandler(FlashController controller, String operation,
                                RequestGate gate, FeatureGuardHandler featureGuardHandler) {
        this.controller = controller;
        this.operation = operation;
        this.gate = gate;
        this.featureGuardHandler = featureGuardHandler;
    }

    public ResponseEntity<?> handle(
            HttpServletRequest request,
            HttpServletResponse response,
            @RequestParam(required = false) Map<String, String> params,
            @RequestBody(required = false) Map<String, Object> body) throws IOException {

        return gate.pass(controller.getMetadata(), toCrudOperation(operation), operation, request, response,
                () -> answer(request, response, params, body));
    }

    private ResponseEntity<?> answer(HttpServletRequest request, HttpServletResponse response,
                                     Map<String, String> params, Map<String, Object> body) throws IOException {
        if ("export".equals(operation)) {
            return controller.export(params != null ? params : Map.of(), response);
        }

        // a restore brings a record back into the count
        if (("create".equals(operation) || "restore".equals(operation))) {
            featureGuardHandler.checkLimit(controller.getMetadata(), request);
        }

        if ("update".equals(operation) || "delete".equals(operation)) {
            controller.requireOwner(extractId(request));
        }

        return switch (operation) {
            case "list" -> controller.list(params != null ? params : Map.of());
            case "getById" -> controller.getById(extractId(request), params);
            case "create" -> controller.create(body != null ? body : Map.of());
            case "update" -> controller.update(extractId(request), body != null ? body : Map.of());
            case "delete" -> controller.delete(extractId(request));
            case "restore" -> controller.restore(extractId(request));
            case "history" -> controller.history(extractId(request));
            default -> throw new IllegalStateException("Unknown operation: " + operation);
        };
    }

    /** As Spring decoded it: an identifier can hold any character. */
    private Object extractId(HttpServletRequest request) {
        var variables = (Map<?, ?>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        return convertId((String) variables.get("id"));
    }

    private Object convertId(String raw) {
        Class<?> type = controller.getMetadata().hasCustomLookupField()
                ? controller.getMetadata().lookupFieldType()
                : controller.getMetadata().idType();
        return ValueConverter.convert(raw, type);
    }

    private CrudOperation toCrudOperation(String op) {
        return switch (op) {
            case "list" -> CrudOperation.LIST;
            case "export" -> CrudOperation.EXPORT;
            case "getById", "history" -> CrudOperation.READ;
            case "create" -> CrudOperation.CREATE;
            case "update", "restore" -> CrudOperation.UPDATE;
            case "delete" -> CrudOperation.DELETE;
            default -> throw new IllegalStateException("Unknown operation: " + op);
        };
    }
}
