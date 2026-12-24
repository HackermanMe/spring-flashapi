package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.annotation.FlashRoute;
import io.github.hackermanme.flashapi.guard.FeatureGuardHandler;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.service.ValueConverter;
import io.github.hackermanme.flashapi.tenant.OwnerContext;
import io.github.hackermanme.flashapi.tenant.ScopeContext;
import io.github.hackermanme.flashapi.tenant.Scopes;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.MethodParameter;
import org.springframework.data.domain.Page;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import io.github.hackermanme.flashapi.registry.FieldMetadata;
import io.github.hackermanme.flashapi.registry.EntityFields;
import java.util.LinkedHashMap;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/** Applies the rules of an entity to the application's routes annotated with {@link FlashRoute}. */
@ControllerAdvice
public final class FlashRouteInterceptor implements AsyncHandlerInterceptor, ResponseBodyAdvice<Object> {

    private volatile Map<Class<?>, FlashController> controllers = Map.of();
    private volatile RequestGate gate;
    private volatile FeatureGuardHandler featureGuardHandler;

    /** Once the entities are known. Until then the annotated routes answer with an error. */
    public void start(RequestMappingHandlerMapping mapping, Map<Class<?>, FlashController> controllers,
                      RequestGate gate, FeatureGuardHandler featureGuardHandler) {
        this.gate = gate;
        this.featureGuardHandler = featureGuardHandler;
        this.controllers = controllers;
        mapping.getHandlerMethods().forEach((info, handler) -> {
            FlashRoute route = handler.getMethodAnnotation(FlashRoute.class);
            if (route != null) requireCheckable(route, handler, info.getPatternValues());
        });
    }

    /** A forgotten owner check must be seen at startup, not by the wrong user. */
    private void requireCheckable(FlashRoute route, HandlerMethod handler, Iterable<String> patterns) {
        EntityMetadata meta = controller(route).getMetadata();
        if (!changesOwnedRecord(route, meta)) return;
        for (String pattern : patterns) {
            if (!pattern.matches(".*\\{\\*?" + Pattern.quote(route.id()) + "(:.*)?}.*")) {
                throw new IllegalStateException("FlashAPI: " + meta.entityName() + " has an owner, but the route "
                        + pattern + " of " + handler.getShortLogMessage() + " has no {" + route.id() + "} to check it. "
                        + "Set @FlashRoute(id = ...) to the right path variable, or to \"\" if the method checks owners itself");
            }
        }
    }

    private static boolean changesOwnedRecord(FlashRoute route, EntityMetadata meta) {
        return meta.hasOwnerField() && !route.id().isEmpty()
                && (route.operation() == CrudOperation.UPDATE || route.operation() == CrudOperation.DELETE);
    }

    private FlashController controller(FlashRoute route) {
        FlashController controller = controllers.get(route.entity());
        if (controller == null) {
            throw new IllegalStateException("FlashAPI: @FlashRoute needs " + route.entity().getName()
                    + " to be a @FlashEntity of a scanned package, with flashapi.crud.enabled=true");
        }
        return controller;
    }

    private static FlashRoute route(Object handler) {
        return handler instanceof HandlerMethod method ? method.getMethodAnnotation(FlashRoute.class) : null;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        FlashRoute route = route(handler);
        if (route == null) return true;
        FlashController controller = controller(route);
        EntityMetadata meta = controller.getMetadata();
        if (request.getDispatcherType() == DispatcherType.ASYNC) {
            // the same request coming back with its result: already checked and counted
            gate.resume(meta, request);
            return true;
        }
        gate.open(meta, route.operation(), request, response);
        try {
            if (route.operation() == CrudOperation.CREATE) featureGuardHandler.checkLimit(meta, request);
            if (changesOwnedRecord(route, meta)) {
                var variables = (Map<?, ?>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                controller.requireOwner(ValueConverter.identifier(meta, variables.get(route.id())));
            }
        } catch (RuntimeException | Error e) {
            gate.close(); // Spring only calls afterCompletion when preHandle returned
            throw e;
        }
        followCallable(request);
        return true;
    }

    /** A Callable runs on another thread, where no tenant would mean every tenant. */
    private static void followCallable(HttpServletRequest request) {
        String tenant = TenantContext.get();
        Scopes scopes = ScopeContext.get();
        OwnerContext.Reader reader = OwnerContext.get();
        WebAsyncUtils.getAsyncManager(request).registerCallableInterceptor(FlashRouteInterceptor.class,
                new CallableProcessingInterceptor() {
                    @Override
                    public <T> void preProcess(NativeWebRequest webRequest, Callable<T> task) {
                        TenantContext.set(tenant);
                        ScopeContext.set(scopes);
                        OwnerContext.set(reader);
                    }

                    @Override
                    public <T> void postProcess(NativeWebRequest webRequest, Callable<T> task, Object result) {
                        TenantContext.clear();
                        ScopeContext.clear();
                        OwnerContext.clear();
                    }
                });
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        FlashRoute route = route(handler);
        if (route == null) return;
        gate.close();
        // the method may have written with its own repository
        switch (route.operation()) {
            case CREATE, UPDATE, DELETE -> controller(route).evictCache();
            default -> { }
        }
    }

    /** The thread goes back to the pool while the result is computed elsewhere. */
    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (route(handler) != null) gate.close();
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return returnType.hasMethodAnnotation(FlashRoute.class);
    }

    /** An entity the route returns shows what the generated routes show: no hidden or write-only attribute. */
    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof Page<?> page) return page.map(this::shown);
        if (body instanceof Iterable<?> items && !(body instanceof Map<?, ?>)) {
            List<Object> shown = new java.util.ArrayList<>();
            items.forEach(item -> shown.add(shown(item)));
            return shown;
        }
        return shown(body);
    }

    private Object shown(Object value) {
        EntityMetadata meta = metadataOf(value);
        if (meta == null) return value;
        Map<String, Object> map = new LinkedHashMap<>();
        for (FieldMetadata field : meta.visibleFields()) {
            try {
                map.put(field.name(), EntityFields.read(field.javaField(), value));
            } catch (IllegalAccessException e) {
                map.put(field.name(), null);
            }
        }
        return map;
    }

    private EntityMetadata metadataOf(Object value) {
        for (Class<?> type = value == null ? null : value.getClass(); type != null; type = type.getSuperclass()) {
            FlashController controller = controllers.get(type); // a proxy of the entity is a subclass of it
            if (controller != null) return controller.getMetadata();
        }
        return null;
    }

    /** Placed after the application's own error handlers: what they leave has the FlashAPI format. */
    public void addErrorFormat(List<HandlerExceptionResolver> resolvers) {
        for (int i = 0; i < resolvers.size(); i++) {
            if (resolvers.get(i) instanceof ExceptionHandlerExceptionResolver handlers) {
                resolvers.add(i + 1, (request, response, handler, failure) ->
                        route(handler) == null ? null : format(handlers, request, response, failure));
                return;
            }
        }
    }

    /** As if one of FlashAPI's endpoints had failed, so that the same exception handler answers. */
    private static ModelAndView format(ExceptionHandlerExceptionResolver handlers, HttpServletRequest request,
                                       HttpServletResponse response, Exception failure) {
        var endpoint = new FlashEndpointHandler(null, null, null, null);
        var handle = ReflectionUtils.findMethod(FlashEndpointHandler.class, "handle", (Class<?>[]) null);
        return handlers.resolveException(request, response, new HandlerMethod(endpoint, handle), failure);
    }
}
