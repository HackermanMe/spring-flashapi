# Webhooks

FlashAPI can notify external systems when data changes. Set `webhook = true` on an entity, configure a URL, and FlashAPI sends an HTTP POST on every create, update, or delete.

---

## Quick Start

### 1. Annotate your entity

```java
@Entity
@FlashEntity(webhook = true)
public class Order {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String status;
    private BigDecimal total;
}
```

### 2. Configure the webhook URL

**application.yml:**

```yaml
flashapi:
  webhook:
    urls:
      - https://hooks.example.com/flashapi
```

**application.properties:**

```properties
flashapi.webhook.urls[0]=https://hooks.example.com/flashapi
```

### 3. Receive events

When an `Order` is created:

```json
POST https://hooks.example.com/flashapi
Content-Type: application/json
X-FlashAPI-Event: CREATE
X-FlashAPI-Entity: Order

{
  "event": "CREATE",
  "entity": "Order",
  "entityId": "42",
  "data": {
    "id": 42,
    "status": "PENDING",
    "total": 199.99
  },
  "timestamp": "2026-07-14T15:30:00Z"
}
```

---

## Webhooks on `@FlashEntity`

```java
@FlashEntity(webhook = true, webhookEvents = {"CREATE", "UPDATE", "DELETE"})
```

| Attribute | Type | Default | Description |
|-----------|------|---------|-------------|
| `webhookEvents` | String[] | `{"CREATE", "UPDATE", "DELETE"}` | Events that trigger webhooks |

### Selective events

```java
// Only fire on create and delete, not updates
@FlashEntity(webhook = true, webhookEvents = {"CREATE", "DELETE"})
public class Payment { ... }
```

---

## Configuration

### application.yml

```yaml
flashapi:
  webhook:
    urls:                              # List of webhook receiver URLs
      - https://hooks.example.com/a
      - https://hooks.internal.io/b
    max-retries: 3                     # Retry failed deliveries (default: 3)
    timeout-seconds: 10                # HTTP timeout per attempt (default: 10)
```

### application.properties

```properties
flashapi.webhook.urls[0]=https://hooks.example.com/a
flashapi.webhook.urls[1]=https://hooks.internal.io/b
flashapi.webhook.max-retries=3
flashapi.webhook.timeout-seconds=10
```

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.webhook.urls` | List<String> | `[]` (empty = disabled) | URLs to POST events to |
| `flashapi.webhook.max-retries` | int | `3` | Max retry attempts on failure |
| `flashapi.webhook.timeout-seconds` | int | `10` | HTTP connect/read timeout per attempt |
| `flashapi.webhook.secret` | String | | Signs every request (see [Verifying the signature](#verifying-the-signature)) |

---

## Payload Format

```json
{
  "event": "CREATE|UPDATE|DELETE",
  "entity": "EntityClassName",
  "entityId": "primaryKeyValue",
  "data": { ... },
  "timestamp": "ISO-8601 instant"
}
```

### Fields

| Field | Type | Description |
|-------|------|-------------|
| `event` | String | `CREATE`, `UPDATE`, or `DELETE` |
| `entity` | String | Simple class name of the entity |
| `entityId` | String | Primary key as string (any type) |
| `data` | Object | All visible fields (respects @FlashHidden/@FlashWriteOnly) |
| `timestamp` | String | ISO-8601 UTC timestamp of the event |

### HTTP Headers

| Header | Value |
|--------|-------|
| `Content-Type` | `application/json` |
| `X-FlashAPI-Event` | Event type (CREATE, UPDATE, DELETE) |
| `X-FlashAPI-Entity` | Entity name |
| `X-FlashAPI-Signature` | `sha256=` and the HMAC-SHA256 of the body, when `flashapi.webhook.secret` is set |
| `X-Correlation-Id` | Id of the request that caused the event (see [observability.md](observability.md)) |

### Verifying the signature

Set a secret, the same on both sides:

```properties
flashapi.webhook.secret=${WEBHOOK_SECRET}
```

The receiver computes the signature over the raw body, before parsing it, and compares in constant time:

```java
Mac mac = Mac.getInstance("HmacSHA256");
mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
boolean authentic = MessageDigest.isEqual(expected.getBytes(UTF_8), signature.getBytes(UTF_8));
```

The signature does not prevent someone from sending a captured request again: refuse events whose `timestamp` is too old.

---

## Delivery Semantics

### Asynchronous

Webhooks fire **after** the database transaction commits, in a separate virtual thread. The API response is never delayed by webhook delivery.

### At-least-once

FlashAPI retries on failure with exponential backoff. A successful delivery (HTTP 2xx) stops retries. This means receivers may get duplicate events - design your handlers to be idempotent.

### Retry schedule (default: 3 retries)

| Attempt | Delay |
|---------|-------|
| 1 | Immediate |
| 2 | 1 second |
| 3 | 2 seconds |
| 4 | 4 seconds |

After all retries fail, the event is logged as a warning and dropped.

### Failure handling

- HTTP 2xx → success, stop
- HTTP 4xx/5xx → retry
- Connection timeout → retry
- DNS failure → retry

---

## Multiple URLs

All configured URLs receive every event. Each URL is delivered independently:

```yaml
flashapi:
  webhook:
    urls:
      - https://analytics.internal/events
      - https://slack-bot.internal/notifications
      - https://audit-system.internal/log
```

If one URL fails, the others still receive their events.

---

## Examples

### Slack notification on order creation

```yaml
flashapi:
  webhook:
    urls:
      - https://hooks.slack.com/services/T00/B00/xxxx
```

Your Slack incoming webhook receives the JSON payload. Use a middleware (AWS Lambda, Cloudflare Worker) to format it into a Slack message if needed.

### Sync to external search index

```java
@Entity
@FlashEntity(webhook = true, webhookEvents = {"CREATE", "UPDATE", "DELETE"})
public class Product { ... }
```

Your search indexing service receives every change and updates Elasticsearch/Algolia/Meilisearch in near-real-time.

### Audit to external system

```java
@Entity
@FlashEntity(webhook = true, webhookEvents = {"UPDATE", "DELETE"})
public class SensitiveRecord { ... }
```

Only fire on modifications, not creation.

---

## Sending events elsewhere

To push the events to SQS, Kafka or another system, declare a `FlashEventBroadcaster`. It is called after the commit, for each entity whose `websocket` attribute is on (the default), next to the webhooks:

```java
@Component
public class QueuePublisher implements FlashEventBroadcaster {

    @Override
    public void broadcast(String entity, String eventType, Map<String, Object> data) {
        // eventType: ENTITY_CREATED, ENTITY_UPDATED, ENTITY_DELETED or ENTITY_RESTORED
    }
}
```

---

## Combining with Other Features

### With Multi-Tenancy

Webhook payloads include the `tenantId` field in `data` (if visible). Your receiver can route events by tenant.

### With Soft Delete

No event is sent when the transaction rolls back. A soft delete fires a `DELETE` event. A restore does NOT fire a webhook (it's mapped to UPDATE internally, and the entity's `webhookEvents` are checked list).

### With @FlashSecured

Webhooks fire regardless of who triggered the operation - they're a server-side concern. Authorization only affects whether the request reaches the business logic.

---

## FAQ

**Q: What happens if no URLs are configured?**

Nothing. The dispatcher is a no-op when `urls` is empty. `webhook = true` has no effect without at least one URL.

**Q: Can I configure different URLs per entity?**

Not via properties. All entities share the same URL list. Use the `X-FlashAPI-Entity` header in your receiver to route by entity, or a `FlashEventBroadcaster` of your own.

**Q: Are webhooks transactional?**

No. Webhooks fire after the transaction commits. If the transaction rolls back, no webhook is sent. However, if the webhook delivery fails, the database change is NOT rolled back - webhooks are fire-and-forget.

**Q: Can I verify webhook authenticity?**

Yes. Set `flashapi.webhook.secret` and check the `X-FlashAPI-Signature` header (see [Verifying the signature](#verifying-the-signature)).

**Q: What about ordering?**

Events for the same entity are dispatched in order within a single JVM. But with multiple instances, ordering is not guaranteed across nodes. Use the `timestamp` field for ordering at the receiver.

**Q: Performance impact?**

Minimal. Webhooks use virtual threads and never block the request. The only overhead is serializing the entity to JSON (nanoseconds for typical entities).

**Q: Can I disable webhooks temporarily?**

Remove all URLs from the configuration:

```yaml
flashapi:
  webhook:
    urls: []
```

Or set the list to empty in environment variables. No code change needed.
