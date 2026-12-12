package io.github.hackermanme.flashapi.websocket;

import java.util.function.Consumer;

/**
 * Carries WebSocket events between the instances of the application. Declare one as a bean to use
 * another broker. Events hold tenant data: only the instances may read or write the channel.
 */
public interface EventRelay {

    /** Sends an event to every instance. Receiving its own events back does an instance no harm. */
    void publish(String event);

    /** Called once, at startup: every event that arrives must be handed to this receiver. */
    void listen(Consumer<String> receiver);
}
