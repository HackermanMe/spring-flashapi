package io.github.hackermanme.flashapi.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.service.FlashEventBroadcaster;
import io.github.hackermanme.flashapi.tenant.Scopes;
import io.github.hackermanme.flashapi.tenant.TenantContext;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

public class FlashWebSocketHandler extends TextWebSocketHandler implements FlashEventBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(FlashWebSocketHandler.class);
    private static final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    /** Session attribute holding the tenant resolved during the handshake. */
    static final String TENANT_ATTRIBUTE = "flashapi.tenant";
    static final String SCOPES_ATTRIBUTE = "flashapi.scopes";

    private final Map<String, Set<WebSocketSession>> subscriptions = new ConcurrentHashMap<>();
    private volatile Map<String, EntityMetadata> entities = Map.of();
    private volatile SecurityEvaluator securityEvaluator;

    public void setAccessRules(List<EntityMetadata> all, SecurityEvaluator evaluator) {
        Map<String, EntityMetadata> byName = new HashMap<>();
        all.forEach(m -> byName.put(m.entityName(), m));
        this.securityEvaluator = evaluator;
        this.entities = byName;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.debug("FlashAPI WebSocket: client connected [{}]", session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            Map<String, Object> msg = mapper.readValue(message.getPayload(), Map.class);
            String action = (String) msg.get("action");
            String topic = (String) msg.get("topic");

            if (topic == null || topic.isEmpty()) return;

            if ("subscribe".equals(action)) {
                subscriptions.computeIfAbsent(topic, k -> new CopyOnWriteArraySet<>()).add(session);
            } else if ("unsubscribe".equals(action)) {
                Set<WebSocketSession> sessions = subscriptions.get(topic);
                if (sessions != null) {
                    sessions.remove(session);
                }
            }
        } catch (Exception e) {
            log.debug("FlashAPI WebSocket: invalid message from [{}]", session.getId());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        for (Set<WebSocketSession> sessions : subscriptions.values()) {
            sessions.remove(session);
        }
    }

    @Override
    public void broadcast(String entity, String eventType, Map<String, Object> data) {
        Map<String, Object> message = Map.of(
                "type", eventType,
                "entity", entity,
                "data", data != null ? data : Map.of(),
                "timestamp", Instant.now().toString()
        );

        String payload;
        try {
            payload = mapper.writeValueAsString(message);
        } catch (Exception e) {
            log.error("FlashAPI WebSocket: failed to serialize event", e);
            return;
        }

        TextMessage textMessage = new TextMessage(payload);
        Set<WebSocketSession> globalSubs = subscriptions.get("/topic/entities");
        Set<WebSocketSession> entitySubs = subscriptions.get("/topic/" + entity.toLowerCase());

        EntityMetadata meta = entities.get(entity);
        String tenant = TenantContext.get();
        Object scope = meta != null && meta.isScoped() && data != null ? data.get(meta.scopeField()) : null;
        sendToAll(globalSubs, textMessage, meta, tenant, scope);
        sendToAll(entitySubs, textMessage, meta, tenant, scope);
    }

    /** Same rules as the REST API: tenant isolation first, then read permission. */
    private boolean mayReceive(WebSocketSession session, EntityMetadata meta, String tenant, Object scope) {
        if (meta == null) return true; // custom event, not tied to a FlashAPI entity
        if (meta.isMultiTenant()
                && (tenant == null || !tenant.equals(session.getAttributes().get(TENANT_ATTRIBUTE)))) {
            return false;
        }
        // a hidden scope field is absent from the event: then only unrestricted users receive it
        if (meta.isScoped() && !(session.getAttributes().get(SCOPES_ATTRIBUTE) instanceof Scopes scopes
                && scopes.allows(scope))) {
            return false;
        }
        return securityEvaluator.canRead(meta, session.getPrincipal());
    }

    private void sendToAll(Set<WebSocketSession> sessions, TextMessage message,
                           EntityMetadata meta, String tenant, Object scope) {
        if (sessions == null) return;
        for (WebSocketSession session : sessions) {
            if (session.isOpen()) {
                if (!mayReceive(session, meta, tenant, scope)) continue;
                try {
                    session.sendMessage(message);
                } catch (IOException e) {
                    log.debug("FlashAPI WebSocket: failed to send to [{}], removing", session.getId());
                    removeSession(session);
                }
            } else {
                removeSession(session);
            }
        }
    }

    private void removeSession(WebSocketSession session) {
        for (Set<WebSocketSession> sessions : subscriptions.values()) {
            sessions.remove(session);
        }
    }
}
