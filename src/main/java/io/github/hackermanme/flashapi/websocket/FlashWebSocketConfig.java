package io.github.hackermanme.flashapi.websocket;

import io.github.hackermanme.flashapi.autoconfigure.FlashProperties;
import io.github.hackermanme.flashapi.tenant.ScopeResolver;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.List;
import java.util.Map;

@Configuration
@ConditionalOnClass(name = "org.springframework.web.socket.config.annotation.EnableWebSocket")
@ConditionalOnProperty(name = "flashapi.websocket.enabled", havingValue = "true", matchIfMissing = true)
@EnableWebSocket
public class FlashWebSocketConfig implements WebSocketConfigurer {

    private static final Logger log = LoggerFactory.getLogger(FlashWebSocketConfig.class);

    private final FlashProperties properties;
    private final FlashWebSocketHandler handler = new FlashWebSocketHandler();

    private final ObjectProvider<TenantResolver> tenantResolver;

    private final ObjectProvider<ScopeResolver> scopeResolver;

    public FlashWebSocketConfig(FlashProperties properties, ObjectProvider<TenantResolver> tenantResolver,
                                ObjectProvider<ScopeResolver> scopeResolver) {
        this.properties = properties;
        this.tenantResolver = tenantResolver;
        this.scopeResolver = scopeResolver;
        log.info("FlashAPI: WebSocket enabled at {}/ws", properties.getBasePath());
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        var registration = registry.addHandler(handler, properties.getBasePath() + "/ws")
                .addInterceptors(captureTenant());
        // without configured origins Spring only accepts same-origin handshakes
        List<String> origins = properties.getWebsocket().getAllowedOrigins();
        if (!origins.isEmpty()) {
            registration.setAllowedOrigins(origins.toArray(String[]::new));
        }
    }

    private HandshakeInterceptor captureTenant() {
        return new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                           WebSocketHandler wsHandler, Map<String, Object> attributes) {
                TenantResolver resolver = tenantResolver.getIfAvailable();
                if (resolver != null && request instanceof ServletServerHttpRequest servlet) {
                    String tenant = resolver.resolve(servlet.getServletRequest());
                    if (tenant != null) attributes.put(FlashWebSocketHandler.TENANT_ATTRIBUTE, tenant);
                }
                ScopeResolver scopes = scopeResolver.getIfAvailable();
                if (scopes != null && request instanceof ServletServerHttpRequest servlet) {
                    attributes.put(FlashWebSocketHandler.SCOPES_ATTRIBUTE, scopes.resolve(servlet.getServletRequest()));
                }
                return true;
            }

            @Override
            public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler wsHandler, Exception exception) {
            }
        };
    }

    @Bean
    public FlashWebSocketHandler flashWebSocketHandler() {
        return handler;
    }
}
