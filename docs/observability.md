# Observability

FlashAPI tells you which operation ran on which entity and how it ended, and gives every request an id you can follow from the caller to your logs.

## Correlation id

Every response carries `X-Correlation-Id`:

- the id the caller sent, when it is made of letters, digits and `. _ : -` (64 characters at most)
- otherwise a new one
- when the application is traced, the trace id instead

You find the same id:

| Where | How |
|-------|-----|
| Logs | `correlationId` in the MDC, during the request and in the background exports it starts |
| Errors | `correlationId` in the body |
| Webhooks | `X-Correlation-Id` header |
| Your code | `Correlation.current()` |

To print it in the logs:

```yaml
logging:
  pattern:
    correlation: "[%X{correlationId:-}] "
```

Use another header with `flashapi.correlation-header`, or set it to an empty value to switch all of this off. Only the URLs under `flashapi.base-path` are concerned.

## Metrics

Add Actuator, and a registry such as Prometheus:

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

FlashAPI then publishes two timers:

| Metric | Tags |
|--------|------|
| `flashapi.operation` | `entity`, `operation` (`list`, `getById`, `create`, `bulkCreate`, `export`, `import`...), `outcome` |
| `flashapi.webhook` | `entity`, `event`, `outcome` (`SUCCESS` or `ERROR`), one measure per attempt |

The `outcome` of an operation is `SUCCESS` or the [error code](error-handling.md#codes) sent to the client. Ids, users and tenants are never tags: they would create one time series each.

For example, in PromQL:

```promql
# refused for lack of permission, per entity
sum by (entity) (rate(flashapi_operation_seconds_count{outcome="ACCESS_DENIED"}[5m]))

# webhooks that fail
sum(rate(flashapi_webhook_seconds_count{outcome="ERROR"}[5m]))
```

For a request refused earlier, by Spring Security or by the idempotency check, look at `http.server.requests`.

## Traces

With Micrometer Tracing on the classpath, each operation is a span inside the span of the request, and webhooks send the `traceparent` header to their receiver. There is nothing to configure in FlashAPI.
