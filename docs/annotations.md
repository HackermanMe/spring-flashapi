# Annotations Reference

FlashAPI uses a minimal set of annotations to control how your JPA entities are exposed as REST endpoints.

## Entity-Level Annotations

### `@FlashEntity`

Marks a JPA entity for automatic REST API generation.

```java
@Entity
@FlashEntity
public class Product {
    @Id @GeneratedValue
    private Long id;
    private String name;
    private BigDecimal price;
}
```

This generates: `GET/POST /products`, `GET/PUT/DELETE /products/{id}`

**Attributes:**

| Attribute | Type | Default | Description |
|-----------|------|---------|-------------|
| `path` | String | `""` (auto-pluralized) | Custom URL path segment |
| `exclude` | String[] | `{}` | Operations to exclude (e.g. `{"DELETE"}`) |
| `only` | String[] | `{}` | Only allow these operations |
| `readonly` | boolean | `false` | Shortcut for `only = {"LIST", "READ"}` |
| `softDelete` | boolean | `false` | Use soft delete instead of hard delete |
| `cache` | boolean | `false` | Enable response caching ([details](cache.md)) |
| `cacheTtl` | int | `300` | Cache TTL in seconds |
| `rateLimit` | boolean | `false` | Enable per-IP rate limiting ([details](rate-limiting.md)) |
| `rateLimitRequests` | int | `100` | Max requests per window per IP |
| `rateLimitWindow` | int | `60` | Rate limit window in seconds |
| `lookupField` | String | `""` | Use a custom field instead of the primary key in URLs (e.g. a UUID field) |
| `currentUserField` | String | `""` | Auto-inject authenticated user into this field on CREATE; stripped from body, read-only on UPDATE |
| `audit` | boolean | `false` | Enable audit logging (replaces `@FlashAudit`) |
| `trackFields` | boolean | `false` | Log field-level changes. Only used if `audit=true` |
| `tenantField` | String | `""` | Field name for multi-tenant isolation (replaces `@FlashMultiTenant`) |
| `webhook` | boolean | `false` | Enable webhook notifications (replaces `@FlashWebhook`) |
| `webhookEvents` | String[] | `{"CREATE","UPDATE","DELETE"}` | Webhook events to fire. Only used if `webhook=true` |
| `maxRecords` | long | `0` | Max records allowed, 0 = unlimited (replaces `@FeatureGuard`) |

> All entities are automatically documented in the [OpenAPI spec](openapi.md) served at `/api/docs`.

**Lookup Field (UUID-based URLs):**

By default, FlashAPI uses the `@Id` field in URLs (`/products/{id}`). If you don't want to expose auto-increment IDs, use `lookupField` to route by a custom field (typically a UUID):

```java
import jakarta.persistence.*;
import java.util.UUID;

@Entity
@FlashEntity(lookupField = "trackingId")
public class Order {
    @Id @GeneratedValue
    private Long id;

    @Column(unique = true, nullable = false, updatable = false)
    private UUID trackingId;

    private String description;

    // JPA lifecycle callback — generates UUID before first insert
    @PrePersist
    private void generateTrackingId() {
        if (this.trackingId == null) this.trackingId = UUID.randomUUID();
    }
}
```

With this configuration, all single-resource URLs use `trackingId` instead of `id`:
```
GET    /api/orders                              — unchanged (list)
POST   /api/orders                              — unchanged (create, UUID auto-generated)
GET    /api/orders/{trackingId}                 — get by UUID
PUT    /api/orders/{trackingId}                 — update by UUID
DELETE /api/orders/{trackingId}                 — delete by UUID
```

> **Conditional endpoints:** The following endpoints only appear if their corresponding feature is enabled on the entity:
>
> | Endpoint | Requires |
> |----------|----------|
> | `POST /api/orders/{trackingId}/restore` | `@FlashEntity(softDelete = true)` |
> | `GET /api/orders/{trackingId}/history` | `@FlashAudit` on the entity |
>
> If `softDelete` is not enabled, `DELETE` is a permanent deletion and there is no restore endpoint.
> If `@FlashAudit` is absent, no history endpoint is generated.

Bulk operations also use the lookup field automatically:
```json
// PUT /api/orders/bulk — each item must include the lookupField
[
  { "trackingId": "550e8400-e29b-41d4-a716-446655440000", "description": "Updated order" },
  { "trackingId": "7c9e6679-7425-40de-944b-e07fc1f90ae7", "description": "Another update" }
]

// DELETE /api/orders/bulk — list of lookupField values
["550e8400-e29b-41d4-a716-446655440000", "7c9e6679-7425-40de-944b-e07fc1f90ae7"]
```

The OpenAPI/Swagger documentation at `/api/docs` automatically reflects the lookup field name and type in path parameters.

**Requirements:**
- The field must exist on the entity (validated at startup — startup fails with a clear error if not)
- It should have `unique = true` and `nullable = false` for reliable lookups
- It should have `updatable = false` to prevent breaking existing URLs
- Supported types: `UUID`, `String`, `Long`, `Integer`
- The `@Id` field is still required and used internally by JPA — it's just hidden from URLs

**Path auto-pluralization rules:**
- `Product` → `products`
- `Category` → `categories`
- `Address` → `addresses`

### `@FlashAudit` *(deprecated)*

> **Use `@FlashEntity(audit = true, trackFields = true)` instead.** Still functional for backward compatibility.

### `@FlashWebhook` *(deprecated)*

> **Use `@FlashEntity(webhook = true)` instead.** Customize events with `webhookEvents = {"CREATE", "DELETE"}`. Still functional for backward compatibility.

Configure receiver URLs via `flashapi.webhook.urls`. See [Webhooks](webhooks.md) for full details.

### `@FlashMultiTenant` *(deprecated)*

> **Use `@FlashEntity(tenantField = "tenantId")` instead.** Still functional for backward compatibility.

See [Multi-Tenancy](multi-tenancy.md) for full details.

### `@FeatureGuard` *(deprecated)*

> **Use `@FlashEntity(maxRecords = 100)` instead.** Still functional for backward compatibility.

See [Feature Guard](feature-guard.md) for full details.

### `@FlashSecured`

Restricts access to auto-generated endpoints by role. Requires Spring Security on the classpath.

```java
@Entity
@FlashEntity
@FlashSecured(read = "USER", write = "EDITOR", delete = "ADMIN")
public class Article { ... }
```

| Attribute | Type | Default | Description |
|-----------|------|---------|-------------|
| `roles` | String[] | `{}` | Required for ALL operations (fallback) |
| `read` | String[] | `{}` | Required for LIST and GET by ID |
| `write` | String[] | `{}` | Required for CREATE, UPDATE, DELETE |
| `create` | String[] | `{}` | Required for POST (overrides write) |
| `update` | String[] | `{}` | Required for PUT (overrides write) |
| `delete` | String[] | `{}` | Required for DELETE (overrides write) |
| `list` | String[] | `{}` | Required for GET collection (overrides read) |

Resolution priority: specific operation > write/read group > roles > "authenticated".

Special values: `"permitAll"` (public), `"authenticated"` (any logged-in user).

> **Tip:** If `auth.getName()` returns a username/email but your `ownerField` is a `@ManyToOne` with a numeric `@Id`, register a `FlashPrincipalResolver` bean. See [Security — Principal Resolution](security.md#principal-resolution).

See [Security](security.md) for full details and examples.

### `@EnableFlashApi`

Activates FlashAPI in your Spring Boot application. Place on your main class.

```java
@SpringBootApplication
@EnableFlashApi
public class MyApp {
    public static void main(String[] args) {
        SpringApplication.run(MyApp.class, args);
    }
}
```

| Attribute | Type | Default | Description |
|-----------|------|---------|-------------|
| `basePackages` | String[] | `{}` (uses annotated class package) | Packages to scan for `@FlashEntity` |
| `basePath` | String | `"/api"` | Base path prefix for all endpoints |

---

## Field-Level Annotations

### `@FlashReadOnly`

Field is visible in GET responses but ignored in POST/PUT request bodies. Use for system-managed fields.

```java
@FlashReadOnly
private LocalDateTime createdAt;

@FlashReadOnly
private LocalDateTime updatedAt;
```

**Behavior:**
- GET responses: included
- POST body: ignored
- PUT body: ignored

### `@FlashWriteOnly`

Field is accepted in POST/PUT request bodies but never included in responses. Use for sensitive data (passport numbers, CNI, secrets).

```java
@FlashWriteOnly
private String numeroCni;
```

**Attributes:**

| Attribute | Type | Default | Description |
|-----------|------|---------|-------------|
| `password` | boolean | `false` | When `true`, the value is automatically hashed with BCrypt before persistence |

**Password hashing example:**

```java
@FlashWriteOnly(password = true)
private String motDePasse;
```

With `password = true`, when a user sends `"motDePasse": "secret123"` in a POST or PUT, FlashAPI automatically hashes it with BCrypt before saving. The hash is stored, never the plain text. Requires `spring-boot-starter-security` on the classpath.

**Behavior:**
- GET responses: excluded
- POST body: accepted (hashed if `password=true`)
- PUT body: accepted (hashed if `password=true`)
- Export: excluded

### `@FlashHidden`

Field is completely invisible to the API. Never returned, never accepted. Use for internal system fields.

```java
@FlashHidden
private String internalToken;

@FlashHidden
private byte[] encryptionKey;
```

**Behavior:**
- GET responses: excluded
- POST body: ignored
- PUT body: ignored

### `@FlashExportExclude`

Field remains visible in API responses but is excluded from exports (CSV, XLSX, PDF). Use for fields that are fine to display in the UI but shouldn't appear in downloaded reports.

```java
@Entity
@FlashEntity
public class Employee {
    @Id @GeneratedValue
    private Long id;

    private String name;

    private String department;

    @FlashExportExclude
    private String personalEmail;

    @FlashExportExclude
    private String phoneNumber;
}
```

**Behavior:**
- GET responses: included (normal)
- POST/PUT body: accepted (normal)
- Export (CSV/XLSX/PDF): excluded

Useful when some data is relevant in the API context but shouldn't be mass-exported (privacy, compliance, or simply irrelevant for reports).

### `@FlashCounter`

Marks an integer field as an auto-maintained counter. Increments when the source entity is created, decrements when deleted. The field is automatically read-only.

```java
@FlashCounter(source = PostLike.class, relation = "post")
private int likeCount;
```

**Attributes:**

| Attribute | Type | Description |
|-----------|------|-------------|
| `source` | Class<?> | Entity class whose creation/deletion drives the counter |
| `relation` | String | `@ManyToOne` field name on the source entity pointing back to this entity |

See [Counters](counters.md) for full documentation.

---

## Field Visibility Matrix

| Annotation | In Response | In Create | In Update | In Export |
|---|---|---|---|---|
| *(none)* | Yes | Yes | Yes | Yes |
| `@FlashReadOnly` | Yes | No | No | Yes |
| `@FlashWriteOnly` | No | Yes | Yes | No |
| `@FlashHidden` | No | No | No | No |
| `@FlashExportExclude` | Yes | Yes | Yes | No |
| `@FlashCounter` | Yes | No | No | Yes |

---

## Service-Level Annotations

### `@FlashService`

Associates a custom service class with a specific entity. FlashAPI delegates CRUD operations to this service instead of the built-in `GenericCrudService`.

```java
@Service
@FlashService(Product.class)
public class InventoryService implements FlashWriteOperations<Product, Long> {
    // FlashAPI calls this service for every write on Product
}
```

Implement `FlashCrudOperations` to handle the reads as well.

By convention, FlashAPI already detects `ProductService` for `Product`. Use `@FlashService` only when:
- Your service name doesn't follow the `{Entity}Service` convention
- Multiple services exist and you need to be explicit

### `@FlashRoute`

Gives a method of your own controller the tenant, permissions, owner check, rate limit, record limit and error format of an entity.

| Attribute | Default | Description |
|-----------|---------|-------------|
| `entity` | required | The `@FlashEntity` whose rules apply |
| `operation` | required | The `CrudOperation` whose permission is required |
| `id` | `"id"` | Path variable of the record, for the owner check. Empty if there is none |

See [custom-service.md](custom-service.md#flashroute-the-rules-of-an-entity-on-your-own-route).

---

## Complete Example

```java
@Entity
@FlashEntity(softDelete = true)
@FlashAudit(trackFields = true)
public class User {

    @Id @GeneratedValue
    @FlashReadOnly
    private Long id;

    private String email;

    private String username;

    @FlashWriteOnly(password = true)
    private String password;

    @FlashReadOnly
    private LocalDateTime createdAt;

    @FlashReadOnly
    private LocalDateTime updatedAt;

    @FlashHidden
    private String refreshToken;
}
```

**Generated endpoints:**
- `GET /api/users` — lists all users (excludes `password`, `refreshToken`)
- `GET /api/users/{id}` — single user (excludes `password`, `refreshToken`)
- `POST /api/users` — accepts `email`, `username`, `password`
- `PUT /api/users/{id}` — accepts `email`, `username`, `password`
- `DELETE /api/users/{id}` — soft-deletes (sets `deletedAt`)

**GET response:**
```json
{
  "data": {
    "id": 1,
    "email": "john@example.com",
    "username": "johndoe",
    "createdAt": "2026-01-15T10:30:00",
    "updatedAt": "2026-03-20T14:22:00"
  }
}
```

**POST request body:**
```json
{
  "email": "john@example.com",
  "username": "johndoe",
  "password": "s3cur3P@ss!"
}
```

Note: `id`, `createdAt`, `updatedAt` are silently ignored in the request body even if sent — no error, just discarded.
