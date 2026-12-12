# Running Several Instances

With one instance, there is nothing to configure. Behind a load balancer, some features need a place to share their state.

| Feature | With the defaults, each instance... | To share it |
|---------|--------------------------------------|-------------|
| Rate limiting | counts on its own: with 3 instances, clients get 3 times the limit | `flashapi.rate-limit.store` |
| Cache | keeps its own copy, stale after a write made elsewhere | `spring.cache.type=redis` |
| WebSocket | only tells its own clients about its own changes | `flashapi.websocket.relay` |
| Idempotency | already shares the keys, in the database | `flashapi.idempotency.store` to use Redis instead |
| Background exports | keeps its files on its own disk | a shared directory (see [export.md](export.md)) |
| Audit delivery | already takes turns with the others | |
| Permissions from a `PermissionResolver` | remembers them for 30 seconds | `flashapi.permissions.cache-seconds=0` to always ask |

## With Redis

Valkey works the same way.

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
```

```yaml
spring:
  application:
    name: shop            # prefix of the keys: applications can share one Redis
  data:
    redis:
      host: redis.internal
      timeout: 500ms      # without it, requests wait up to a minute when Redis is down
  cache:
    type: redis
flashapi:
  rate-limit:
    store: redis
  websocket:
    relay: redis
  idempotency:
    store: redis          # optional, the database is fine too
```

When Redis stops answering:

| Feature | What happens |
|---------|--------------|
| Rate limiting | Requests are no longer limited, with a warning in the log |
| Cache | Answers come from the database |
| WebSocket | Each instance still serves its own clients. Events sent meanwhile by the others are lost |
| Idempotency | Requests that carry a key fail with a 500 and are not executed. They can be sent again |

The relay needs Redis at startup: an instance that cannot listen to the others does not start.

Redis then holds API answers and events of every tenant. Protect it like your database: private network, password, TLS.

## Without Redis

Rate limits can be counted in the database the application already has:

```yaml
flashapi:
  rate-limit:
    store: jdbc
```

Each limited request costs a short transaction. Prefer Redis above a few hundred requests per second. The table is created by Hibernate, or by this script when you manage the schema yourself:

```sql
CREATE TABLE flash_rate_limits (
    id VARCHAR(64) PRIMARY KEY,
    hits BIGINT NOT NULL,
    ends_at BIGINT NOT NULL
);
CREATE INDEX idx_rate_limit_ends_at ON flash_rate_limits (ends_at);
```

There is no database store for the cache: it would read a database to avoid reading a database.

## With something else

Each store is an interface. Declare a bean, and FlashAPI uses it instead of its own:

| Interface | For |
|-----------|-----|
| `RateLimitStore` | Counting requests |
| `IdempotencyStore` | Keeping keys and answers |
| `EventRelay` | Carrying WebSocket events |
| Spring's `CacheManager` | The cache |

For example, events over RabbitMQ. Each instance needs a queue of its own, since all of them must receive every event:

```java
@Component
public class RabbitEventRelay implements EventRelay {

    private final RabbitTemplate rabbit;
    private volatile Consumer<String> receiver = event -> {};

    public RabbitEventRelay(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    @Override
    public void publish(String event) {
        rabbit.convertAndSend("flashapi.events", "", event);
    }

    @Override
    public void listen(Consumer<String> receiver) {
        this.receiver = receiver;
    }

    @RabbitListener(bindings = @QueueBinding(value = @Queue, // anonymous and temporary
            exchange = @Exchange(name = "flashapi.events", type = "fanout")))
    void received(String event) {
        receiver.accept(event);
    }
}
```

The receiving instance applies the same rules as the sending one: an event only reaches the clients of its tenant, in their scope, who may read the entity.
