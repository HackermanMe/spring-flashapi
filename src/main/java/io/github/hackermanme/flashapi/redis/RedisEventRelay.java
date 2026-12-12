package io.github.hackermanme.flashapi.redis;

import io.github.hackermanme.flashapi.websocket.EventRelay;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Over Redis pub/sub: an instance that is away misses what is said meanwhile. */
public final class RedisEventRelay implements EventRelay, DisposableBean {

    private final StringRedisTemplate redis;
    private final String channel;
    private final RedisMessageListenerContainer container = new RedisMessageListenerContainer();
    // one thread, so that events keep their order
    private final ExecutorService receiving = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("flashapi-events").factory());

    public RedisEventRelay(RedisConnectionFactory connections, String channel) {
        this.redis = new StringRedisTemplate(connections);
        this.channel = channel;
        container.setConnectionFactory(connections);
        container.setTaskExecutor(receiving);
        container.afterPropertiesSet();
    }

    @Override
    public void publish(String event) {
        redis.convertAndSend(channel, event);
    }

    @Override
    public void listen(Consumer<String> receiver) {
        container.addMessageListener((message, pattern) ->
                receiver.accept(new String(message.getBody(), StandardCharsets.UTF_8)), new ChannelTopic(channel));
        container.start();
    }

    @Override
    public void destroy() throws Exception {
        container.destroy();
        receiving.shutdown();
    }
}
