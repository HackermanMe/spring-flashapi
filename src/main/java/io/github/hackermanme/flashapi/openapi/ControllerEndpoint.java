package io.github.hackermanme.flashapi.openapi;

import java.util.List;

public record ControllerEndpoint(
        String path,
        String httpMethod,
        String tag,
        String operationId,
        String summary,
        List<EndpointParameter> parameters,
        Class<?> requestBodyType,
        Class<?> returnType,
        boolean flashRoute
) {

    public ControllerEndpoint(String path, String httpMethod, String tag, String operationId, String summary,
                              List<EndpointParameter> parameters, Class<?> requestBodyType, Class<?> returnType) {
        this(path, httpMethod, tag, operationId, summary, parameters, requestBodyType, returnType, false);
    }

    public record EndpointParameter(
            String name,
            String in,
            boolean required,
            Class<?> type,
            String defaultValue
    ) {}
}
