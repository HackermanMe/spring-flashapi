# Configuration

FlashAPI is configured via standard Spring Boot properties. You can use **either** `application.yml` **or** `application.properties` - both work identically. Use whichever your project already has.

> **Important:** You do NOT need both files. If your project uses `application.properties`, configure FlashAPI there. If it uses `application.yml`, configure it there. FlashAPI reads from the same Spring `Environment` as any other Spring Boot feature.

---

## All Properties (both formats)

### YAML format (`application.yml`)

```yaml
flashapi:
  base-path: /api
  default-page-size: 20
  max-page-size: 100
  audit:
    enabled: true
  soft-delete:
    attribute-name: deletedAt
  export:
    max-rows: 0
    reports-path: flashapi/reports
  bulk:
    max-items: 100
  relations:
    max-depth: 1
  tenant:
    header-name: X-Tenant-Id
  webhook:
    urls:
      - https://hooks.example.com/flashapi
    max-retries: 3
    timeout-seconds: 10
  openapi:
    enabled: true
    title: FlashAPI
    version: 1.0.0
    description: Auto-generated REST API documentation
    docs-path: /api/docs
```

### Properties format (`application.properties`)

```properties
flashapi.base-path=/api
flashapi.default-page-size=20
flashapi.max-page-size=100
flashapi.audit.enabled=true
flashapi.soft-delete.attribute-name=deletedAt
flashapi.export.max-rows=0
flashapi.export.reports-path=flashapi/reports
flashapi.bulk.max-items=100
flashapi.relations.max-depth=1
flashapi.tenant.header-name=X-Tenant-Id
flashapi.webhook.urls[0]=https://hooks.example.com/flashapi
flashapi.webhook.max-retries=3
flashapi.webhook.timeout-seconds=10
flashapi.openapi.enabled=true
flashapi.openapi.title=FlashAPI
flashapi.openapi.version=1.0.0
flashapi.openapi.description=Auto-generated REST API documentation
flashapi.openapi.docs-path=/api/docs
```

---

## Property Reference

### Core

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.base-path` | String | `/api` | URL prefix for all generated endpoints |
| `flashapi.default-page-size` | int | `20` | Default number of items per page |
| `flashapi.max-page-size` | int | `100` | Maximum allowed page size (caps the `?size=` param) |
| `flashapi.strict-filters` | boolean | `true` | Answer 400 to a filter that does not exist, instead of ignoring it and returning too many records |
| `flashapi.describe` | boolean | `true` | Serve `{base-path}/describe`, what an interface builds itself from (see [openapi.md](openapi.md#description-for-interfaces)) |
| `flashapi.correlation-header` | String | `X-Correlation-Id` | Header carrying the correlation id, empty to switch it off (see observability.md) |
| `flashapi.websocket.allowed-origins` | List | empty | Origins allowed to open the WebSocket (empty: same origin only) |
| `flashapi.health.enabled` | boolean | `false` | Expose `/health` (liveness) and `/ready` (readiness, checks the database) |
| `flashapi.tenant.trust-header` | boolean | `false` | Accept the tenant sent in the header by clients (see multi-tenancy.md) |
| `flashapi.tenant.source` | enum | `header` | `header`, `jwt-claim` or `issuer` (see multi-tenancy.md) |
| `flashapi.tenant.claim` | String | `tenant_id` | Claim read by `jwt-claim` |
| `flashapi.tenant.issuer-pattern` | String | | Regex with a `tenant` group, for `issuer` |
| `flashapi.scope.claim` | String | `data_scopes` | Token claim listing the allowed `scopeField` values |
| `flashapi.permissions.cache-seconds` | int | `30` | How long a `PermissionResolver` answer is reused (see security.md) |

### AI agents

See [mcp.md](mcp.md).

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.mcp.enabled` | boolean | `false` | Serve the entities to AI agents at `/api/mcp` |
| `flashapi.mcp.secret` | String | | Signs what waits for an approval, at least 32 characters. Without it, such operations are not offered |
| `flashapi.mcp.approve` | List | `delete` | Operations a person must confirm: `delete`, `update`, or empty |
| `flashapi.mcp.ttl-seconds` | int | `900` | Time to confirm |
| `flashapi.mcp.public-url` | String | | Address of the API as people reach it, behind a proxy |
| `flashapi.mcp.approval-url` | String | | Your own page that shows what an agent asks, in place of the one of the server |
| `flashapi.mcp.allowed-origins` | List | empty | Other sites whose pages may call it |

### Several instances

See [scaling.md](scaling.md).

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.rate-limit.store` | enum | `memory` | `memory`, `jdbc` or `redis` |
| `flashapi.idempotency.store` | enum | `jpa` | `jpa` or `redis` |
| `flashapi.websocket.relay` | enum | `none` | `none` or `redis` |

### Feature switches

Everything below is on unless stated otherwise. Switching a feature off removes its endpoints, for every entity, from the API and the OpenAPI document.

| Property | Default | Per entity, on `@FlashEntity` |
|----------|---------|-------------------------------|
| `flashapi.crud.enabled` | `true` | `only`, `exclude`, `readonly` |
| `flashapi.export.enabled` | `true` | `export = false` |
| `flashapi.import.enabled` | `true` | `importable` (off by default) |
| `flashapi.bulk.enabled` | `true` | `bulk = false` |
| `flashapi.audit.enabled` | `true` | `audit = false` |
| `flashapi.webhook.enabled` | `true` | `webhook` (off by default) |
| `flashapi.cache.enabled` | `true` | `cache` (off by default) |
| `flashapi.rate-limit.enabled` | `true` | `rateLimit` (off by default) |
| `flashapi.websocket.enabled` | `true` | `websocket = false` |
| `flashapi.openapi.enabled` | `true` | |
| `flashapi.dashboard.enabled` | `false` | |
| `flashapi.idempotency.enabled` | `false` | |
| `flashapi.health.enabled` | `false` | |
| `flashapi.mcp.enabled` | `false` | `mcp` (`{}` hides the entity from agents) |
| `flashapi.endpoints-only` | `false` | Generate write endpoints only for entities with a `@FlashService` (see custom-service.md) |

`flashapi.crud.enabled=false` exposes no entity at all: OpenAPI, dashboard and entity events go with it.

Soft delete has no global switch on purpose: turning it off would bring deleted records back and make every later deletion final. Set it per entity with `softDelete`.

### Audit

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.audit.enabled` | boolean | `true` | Global toggle for audit trail |
| `flashapi.audit.table-name` | String | `flash_audit_log` | Deprecated, never applied: the table is always `flash_audit_log` |
| `flashapi.audit.http.url` | String | | Copies the entries to this URL (see audit.md) |
| `flashapi.audit.http.authorization` | String | | Value of the `Authorization` header |
| `flashapi.audit.http.timeout-seconds` | int | `10` | Time given to the service to answer |
| `flashapi.audit.chain-secret` | String | | Seals the entries to detect tampering, adds `GET /api/audit/verify` |
| `flashapi.audit.verify-permission` | String | `ADMIN` | Role or permission needed to call it |

### Soft Delete

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.soft-delete.attribute-name` | String | `deletedAt` | Java field name used for soft delete timestamps (maps to `deleted_at` column in DB) |

### Export

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.export.max-rows` | int | `0` | Maximum rows per export (`0` = unlimited). Truncates and logs a warning when exceeded. |
| `flashapi.export.reports-path` | String | `flashapi/reports` | Classpath path where FlashAPI looks for custom `.jrxml` PDF templates |
| `flashapi.export.background.directory` | String | | Turns on background exports: where the files are kept. Share it between instances (see export.md) |
| `flashapi.export.background.threshold` | int | `10000` | Rows above which an export goes to the background |
| `flashapi.export.background.retention-hours` | int | `24` | How long a finished file is kept |
| `flashapi.export.background.max-per-user` | int | `3` | Exports one user can have running |
| `flashapi.export.background.threads` | int | `2` | Exports one instance runs at a time |

### Import

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.import.max-rows` | int | `10000` | Rows accepted per file. Returns HTTP 413 above (see import.md) |

### Bulk

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.bulk.max-items` | int | `100` | Maximum items per bulk request. Returns HTTP 413 if exceeded. |

### Relations

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.relations.max-depth` | int | `1` | Maximum depth for `?expand` recursion. `1` = direct relations only. |

### Tenant

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.tenant.header-name` | String | `X-Tenant-Id` | HTTP header used to resolve the current tenant |

### Webhook

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.webhook.urls` | List<String> | `[]` | URLs to POST webhook events to |
| `flashapi.webhook.max-retries` | int | `3` | Max retry attempts per delivery |
| `flashapi.webhook.timeout-seconds` | int | `10` | HTTP timeout per attempt in seconds |
| `flashapi.webhook.secret` | String | | Signs every request with HMAC-SHA256 (see webhooks.md) |

### OpenAPI

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `flashapi.openapi.enabled` | boolean | `true` | Enable/disable auto-generated API documentation |
| `flashapi.openapi.title` | String | `FlashAPI` | Title shown in Swagger UI header |
| `flashapi.openapi.version` | String | `1.0.0` | API version shown in the spec |
| `flashapi.openapi.description` | String | `Auto-generated REST API documentation` | Description in the OpenAPI info block |
| `flashapi.openapi.docs-path` | String | `/api/docs` | URL path where Swagger UI and spec are served |

---

## Overriding per entity

Properties provide global defaults. Entity-level annotations override them:

- `@FlashEntity(softDelete = true)` enables soft delete for one entity even if it's not the global default
- `@FlashEntity(audit = false)` disables audit for one entity even if globally enabled
- `@FlashEntity(cache = true)` enables caching for one entity without changing the global config
- `@FlashEntity(rateLimit = true)` enables rate limiting for one entity

---

## Environment-specific configuration

Use Spring profiles for different environments.

**YAML (multi-document):**

```yaml
# application.yml (shared defaults)
flashapi:
  base-path: /api
  audit:
    enabled: true

---
spring:
  config:
    activate:
      on-profile: dev

flashapi:
  max-page-size: 1000

---
spring:
  config:
    activate:
      on-profile: prod

flashapi:
  max-page-size: 50
```

**Properties (profile-specific files):**

```properties
# application.properties (shared defaults)
flashapi.base-path=/api
flashapi.audit.enabled=true
```

```properties
# application-dev.properties
flashapi.max-page-size=1000
```

```properties
# application-prod.properties
flashapi.max-page-size=50
```

---

## Programmatic configuration

All FlashAPI beans are created with `@ConditionalOnMissingBean`. You can replace any of them by defining your own bean with the same type:

```java
@Configuration
public class MyFlashConfig {

    @Bean
    public AuditService auditService(EntityManager em) {
        return new MyAuditService(em); // extends AuditService
    }
}
```

FlashAPI detects your bean and backs off from creating its own.

### Replaceable beans

| Bean type | Purpose | Default implementation |
|-----------|---------|----------------------|
| `GenericCrudService` | Core CRUD logic | Criteria API-based |
| `AuditService` | Audit trail recording | JPA-based |
| `SoftDeleteHandler` | Soft delete logic | Reflection-based |
| `ExportHandler` | CSV/XLSX/PDF export | Streaming exporters |
| `BulkHandler` | Bulk operations | Best-effort per-item |
| `RelationExpander` | Expand relations | Reflection-based |
| `FlashCacheManager` | Response caching | Spring Cache abstraction |
| `FlashRateLimiter` | Rate limiting | In-memory token bucket |
| `ServiceResolver` | Custom service detection | Convention + @FlashService |
| `FlashExceptionHandler` | Error response formatting | Standard JSON errors |

---

## Minimal vs. full configuration

### Minimal (zero config)

FlashAPI works with no configuration at all. Just add the dependency and `@EnableFlashApi`:

```java
@SpringBootApplication
@EnableFlashApi
public class MyApp { }
```

All defaults apply. Endpoints are at `/api/{entity}`.

### Typical production setup

**application.properties:**

```properties
flashapi.base-path=/api/v1
flashapi.default-page-size=25
flashapi.max-page-size=50
flashapi.export.max-rows=10000
flashapi.bulk.max-items=50
flashapi.openapi.title=My Service API
flashapi.openapi.version=2.1.0
```

**application.yml:**

```yaml
flashapi:
  base-path: /api/v1
  default-page-size: 25
  max-page-size: 50
  export:
    max-rows: 10000
  bulk:
    max-items: 50
  openapi:
    title: My Service API
    version: 2.1.0
```

---

## FAQ

**Q: Do I need to create a `application.yml` if I already have `application.properties`?**

No. FlashAPI reads standard Spring Boot properties. Configure it in whatever file your project uses.

**Q: Can I mix `.yml` and `.properties`?**

Yes. Spring Boot supports having both `application.yml` and `application.properties` simultaneously. Properties from both files are merged. But for simplicity, stick to one format.

**Q: What if I don't configure anything?**

Everything works with sensible defaults. The table above shows all default values.

**Q: Can I use environment variables?**

Yes. Spring Boot property binding supports environment variables:

```bash
FLASHAPI_BASE_PATH=/api/v2
FLASHAPI_DEFAULT_PAGE_SIZE=50
FLASHAPI_OPENAPI_TITLE=My API
```

The naming convention is: uppercase, dots replaced by underscores, hyphens removed.

**Q: Can I use command-line arguments?**

Yes:

```bash
java -jar myapp.jar --flashapi.base-path=/api/v2 --flashapi.max-page-size=50
```
