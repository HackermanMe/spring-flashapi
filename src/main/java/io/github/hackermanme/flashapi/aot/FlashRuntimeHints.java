package io.github.hackermanme.flashapi.aot;

import org.springframework.util.ClassUtils;
import org.springframework.aot.hint.TypeReference;
import java.util.Map;
import io.github.hackermanme.flashapi.audit.AuditChain;
import io.github.hackermanme.flashapi.audit.AuditEntry;
import io.github.hackermanme.flashapi.controller.AuditEndpoint;
import io.github.hackermanme.flashapi.controller.DescribeEndpoint;
import io.github.hackermanme.flashapi.controller.ExportEndpoint;
import io.github.hackermanme.flashapi.controller.ExportJobsEndpoint;
import io.github.hackermanme.flashapi.controller.FlashBulkEndpointHandler;
import io.github.hackermanme.flashapi.controller.FlashEndpointHandler;
import io.github.hackermanme.flashapi.controller.ImportEndpoint;
import io.github.hackermanme.flashapi.controller.McpEndpoint;
import io.github.hackermanme.flashapi.dashboard.DashboardController;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.openapi.OpenApiController;
import io.github.hackermanme.flashapi.webhook.WebhookEvent;
import org.springframework.aot.hint.BindingReflectionHintsRegistrar;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

import java.util.List;

/** What FlashAPI itself reaches by reflection, for a native executable. */
final class FlashRuntimeHints implements RuntimeHintsRegistrar {

    /** Their routes are registered by hand: Spring does not see these classes as controllers. */
    static final List<Class<?>> ENDPOINTS = List.of(FlashEndpointHandler.class, FlashBulkEndpointHandler.class,
            ExportEndpoint.class, ExportJobsEndpoint.class, ImportEndpoint.class, AuditEndpoint.class,
            McpEndpoint.class, DescribeEndpoint.class, OpenApiController.class, DashboardController.class);

    /** Looked for by name, to know which optional dependencies are there. */
    static final List<String> OPTIONAL = List.of(
            "org.springframework.security.core.context.SecurityContextHolder",
            "org.springframework.web.socket.WebSocketSession",
            "jakarta.validation.ConstraintViolationException",
            "org.apache.poi.xssf.streaming.SXSSFWorkbook",
            "org.apache.poi.xssf.eventusermodel.XSSFReader",
            "net.sf.jasperreports.pdf.JRPdfExporter");

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        for (Class<?> endpoint : ENDPOINTS) {
            hints.reflection().registerType(endpoint, MemberCategory.INVOKE_PUBLIC_METHODS);
        }
        for (String name : OPTIONAL) hints.reflection().registerTypeIfPresent(classLoader, name);

        new BindingReflectionHintsRegistrar().registerReflectionHints(hints.reflection(), AuditEntry.class,
                AuditChain.Report.class, ErrorMessages.FieldError.class, WebhookEvent.class);
        // private records, written as JSON
        Map.of("org.springframework.data.redis.core.StringRedisTemplate", "redis.RedisIdempotencyStore$Entry",
                "org.springframework.web.socket.WebSocketSession", "websocket.FlashWebSocketHandler$Event",
                "org.springframework.web.servlet.DispatcherServlet", "controller.McpApprovals$Pending")
                .forEach((needed, name) -> {
                    if (!ClassUtils.isPresent(needed, classLoader)) return;
                    hints.reflection().registerType(TypeReference.of("io.github.hackermanme.flashapi." + name),
                            MemberCategory.INVOKE_DECLARED_CONSTRUCTORS, MemberCategory.INVOKE_DECLARED_METHODS);
                });

        hints.resources().registerResourceBundle("flashapi.errors").registerResourceBundle("flashapi.export");
    }
}
