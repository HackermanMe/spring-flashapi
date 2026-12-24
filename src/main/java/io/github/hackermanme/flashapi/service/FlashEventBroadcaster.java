package io.github.hackermanme.flashapi.service;

import java.util.Map;

public interface FlashEventBroadcaster {
    void broadcast(String entity, String eventType, Map<String, Object> data);

    /** @param owner identifier of the only user who may read the record, null when it has none or anyone may */
    default void broadcast(String entity, String eventType, Map<String, Object> data, String owner) {
        broadcast(entity, eventType, data);
    }
}
