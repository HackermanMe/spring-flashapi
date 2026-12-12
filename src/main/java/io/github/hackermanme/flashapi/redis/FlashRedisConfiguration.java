package io.github.hackermanme.flashapi.redis;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.hackermanme.flashapi.idempotency.IdempotencyStore;
import io.github.hackermanme.flashapi.ratelimit.RateLimitStore;
import io.github.hackermanme.flashapi.websocket.EventRelay;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** What several instances share through the Redis of {@code spring.data.redis}. */
@Configuration
@ConditionalOnClass(StringRedisTemplate.class)
public class FlashRedisConfiguration {

    /** Applications can share one Redis. */
    private final String prefix;

    public FlashRedisConfiguration(@Value("${spring.application.name:application}") String application) {
        this.prefix = "flashapi:" + application + ":";
    }

    @Bean
    @ConditionalOnMissingBean(RateLimitStore.class)
    @ConditionalOnProperty(name = "flashapi.rate-limit.store", havingValue = "redis")
    public RedisRateLimitStore flashRedisRateLimitStore(RedisConnectionFactory connections) {
        return new RedisRateLimitStore(new StringRedisTemplate(connections), prefix + "rate:");
    }

    @Bean
    @ConditionalOnMissingBean(IdempotencyStore.class)
    @ConditionalOnProperty(name = "flashapi.idempotency.store", havingValue = "redis")
    public RedisIdempotencyStore flashRedisIdempotencyStore(RedisConnectionFactory connections, ObjectMapper json) {
        return new RedisIdempotencyStore(new StringRedisTemplate(connections), prefix + "idempotency:", json);
    }

    @Bean
    @ConditionalOnMissingBean(EventRelay.class)
    @ConditionalOnProperty(name = "flashapi.websocket.relay", havingValue = "redis")
    public RedisEventRelay flashRedisEventRelay(RedisConnectionFactory connections) {
        return new RedisEventRelay(connections, prefix + "events");
    }
}
