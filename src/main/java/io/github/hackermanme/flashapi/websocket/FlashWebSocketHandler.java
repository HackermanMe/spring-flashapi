package io.github.hackermanme.flashapi.websocket;

import io.github.hackermanme.flashapi.json.Json;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.service.FlashEventBroadcaster;
import io.github.hackermanme.flashapi.tenant.OwnerContext;
import io.github.hackermanme.flashapi.tenant.Scopes;
import io.github.hackermanme.flashapi.tenant.TenantContext;
import io.github.hackermanme.flashapi.tenant.TenantHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class FlashWebSocketHandler extends TextWebSocketHandler implements FlashEventBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(FlashWebSocketHandler.class);
    private static final ObjectMapper mapper = Json.MAPPER;

    private static final int SEND_TIMEOUT_MILLIS = 10_000;
    private static final int SEND_BUFFER_BYTES = 512 * 1024;
    private static final int MAX_TOPICS = 100;
    private static final int MAX_TOPIC_LENGTH = 200;

    /** Session attribute holding the tenant resolved during the handshake. */
    static final String TENANT_ATTRIBUTE = "flashapi.tenant";
    static final String SCOPES_ATTRIBUTE = "flashapi.scopes";
    static final String READER_ATTRIBUTE = "flashapi.reader";

    private record Client(WebSocketSession session, Set<String> topics) {}

    /**
     * An event on its way to the clients of every instance, with what is needed to choose them.
     *
     * @param known whether the entity is one of FlashAPI: an instance that does not know it must not guess
     */
    private record Event(String origin, String entity, boolean known, String tenant, String scope, String owner,
                         String message) {}

    private final String instance = UUID.randomUUID().toString();
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private volatile Map<String, EntityMetadata> entities = Map.of();
    private volatile SecurityEvaluator securityEvaluator;
    private EventRelay relay;

    public void setAccessRules(List<EntityMetadata> all, SecurityEvaluator evaluator) {
        Map<String, EntityMetadata> byName = new HashMap<>();
        all.forEach(m -> byName.put(m.entityName(), m));
        this.securityEvaluator = evaluator;
        this.entities = byName;
    }

    /** Shares events with the other instances. */
    void setRelay(EventRelay relay) {
        this.relay = relay;
        relay.listen(this::receive);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.debug("FlashAPI WebSocket: client connected [{}]", session.getId());
        // two requests can have something to say to the same client at the same time
        var safe = new ConcurrentWebSocketSessionDecorator(session, SEND_TIMEOUT_MILLIS, SEND_BUFFER_BYTES);
        clients.put(session.getId(), new Client(safe, ConcurrentHashMap.newKeySet()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            Map<String, Object> msg = mapper.readValue(message.getPayload(), Map.class);
            String topic = (String) msg.get("topic");
            Client client = clients.get(session.getId());
            if (client == null || topic == null || topic.isEmpty()) return;

            if ("subscribe".equals(msg.get("action"))) {
                if (topic.length() <= MAX_TOPIC_LENGTH && client.topics().size() < MAX_TOPICS) client.topics().add(topic);
            } else if ("unsubscribe".equals(msg.get("action"))) {
                client.topics().remove(topic);
            }
        } catch (Exception e) {
            log.debug("FlashAPI WebSocket: invalid message from [{}]", session.getId());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        clients.remove(session.getId());
    }

    @Override
    public void broadcast(String entity, String eventType, Map<String, Object> data) {
        broadcast(entity, eventType, data, null);
    }

    @Override
    public void broadcast(String entity, String eventType, Map<String, Object> data, String owner) {
        EntityMetadata meta = entities.get(entity);
        Object scope = meta != null && meta.isScoped() && data != null ? data.get(meta.scopeField()) : null;
        Event event;
        String shared;
        try {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("type", eventType);
            message.put("entity", entity);
            if (meta != null) message.put("path", meta.path()); // the one of the routes
            message.put("data", data != null ? data : Map.of());
            message.put("timestamp", Instant.now().toString());
            event = new Event(instance, entity, meta != null, TenantContext.get(),
                    scope == null ? null : scope.toString(), owner, mapper.writeValueAsString(message));
            shared = relay == null ? null : mapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            log.error("FlashAPI WebSocket: failed to serialize event", e);
            return;
        }

        deliver(event);
        if (shared == null) return;
        try {
            relay.publish(shared);
        } catch (RuntimeException e) {
            log.warn("FlashAPI WebSocket: an event of {} did not reach the other instances", entity, e);
        }
    }

    private void receive(String shared) {
        Event event;
        try {
            event = mapper.readValue(shared, Event.class);
        } catch (JsonProcessingException e) {
            log.warn("FlashAPI WebSocket: unreadable event from another instance", e);
            return;
        }
        if (instance.equals(event.origin())) return;
        // as on the instance that sent it: a PermissionResolver may look at the tenant
        TenantContext.set(event.tenant());
        try {
            deliver(event);
        } finally {
            TenantContext.clear();
        }
    }

    private void deliver(Event event) {
        EntityMetadata meta = entities.get(event.entity());
        // during a deployment, the sender can be ahead: without its rules, nobody may see the event
        if (meta == null && event.known()) return;
        Set<String> topics = new HashSet<>(List.of("/topic/entities", "/topic/" + event.entity().toLowerCase()));
        if (meta != null) topics.add("/topic/" + meta.path());
        TextMessage message = new TextMessage(event.message());
        for (Client client : clients.values()) {
            // once, however many of its topics the event belongs to
            if (!Collections.disjoint(client.topics(), topics)) send(client.session(), message, meta, event);
        }
    }

    private void send(WebSocketSession session, TextMessage message, EntityMetadata meta, Event event) {
        if (!session.isOpen()) {
            clients.remove(session.getId());
            return;
        }
        if (!mayReceive(session, meta, event)) return;
        try {
            session.sendMessage(message);
        } catch (IOException | RuntimeException e) {
            // closed meanwhile, or too slow: the others must still receive the event
            log.debug("FlashAPI WebSocket: failed to send to [{}], removing", session.getId(), e);
            clients.remove(session.getId());
        }
    }

    /** Same rules as the REST API: tenant, scope and owner first, then read permission. */
    private boolean mayReceive(WebSocketSession session, EntityMetadata meta, Event event) {
        if (meta == null) return true; // custom event, not tied to a FlashAPI entity
        if (meta.isMultiTenant()
                && (event.tenant() == null || !event.tenant().equals(session.getAttributes().get(TENANT_ATTRIBUTE)))) {
            return false;
        }
        // a hidden scope field is absent from the event: then only unrestricted users receive it
        if (meta.isScoped() && !(session.getAttributes().get(SCOPES_ATTRIBUTE) instanceof Scopes scopes
                && scopes.allows(event.scope()))) {
            return false;
        }
        if (meta.ownerReads()) {
            if (!(session.getAttributes().get(READER_ATTRIBUTE) instanceof OwnerContext.Reader reader)) return false;
            if (TenantHandler.restrictedToOwner(meta, reader)
                    && (event.owner() == null || !event.owner().equals(reader.identifier()))) return false;
        }
        return securityEvaluator.canRead(meta, session.getPrincipal());
    }
}
