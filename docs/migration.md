# Migration Guide

This guide helps you upgrade between major versions of Spring FlashAPI.

---

## v5.x → v6.0.0

### Breaking Changes

#### 1. A filter that does not exist is refused

`?pric.gte=100` used to be ignored, and every product came back. It now answers 400 `UNKNOWN_FILTER`, with the fields available. The same goes for an operator that does not exist, and for a filter on a relation the caller may not list (`UNSUPPORTED_FILTER`).

If your requests carry parameters of their own on the generated routes, set `flashapi.strict-filters=false` to keep the previous behaviour. Entities read by your own `FlashCrudOperations` are not concerned: their parameters are theirs.

#### 2. The OpenAPI document describes more

Generated clients change: answers now refer to a schema per entity (`Product`), its fields that can be empty are marked `nullable`, and the inputs have the ids of the relations (`categoryId`).

### New

- `@FlashSecured(ownerField = "author", ownerReads = true)`: each user only sees their own records, in lists, exports, history and events. See [Security](security.md#owner-based-access-control).
- `flashapi.mcp.enabled=true`: your entities as tools for AI agents. See [AI Agents](mcp.md).

---

## v4.x → v5.0.0

### Breaking Changes

#### 1. The old annotations are removed

`@FlashAudit`, `@FlashMultiTenant`, `@FlashWebhook` and `@FeatureGuard` no longer exist. Move their settings to `@FlashEntity`:

| Before | After |
|--------|-------|
| `@FlashAudit(trackFields = true)` | `@FlashEntity(trackFields = true)` |
| `@FlashAudit(enabled = false)` | `@FlashEntity(audit = false)` |
| `@FlashMultiTenant(field = "tenantId")` | `@FlashEntity(tenantField = "tenantId")` |
| `@FlashWebhook(events = {"CREATE"})` | `@FlashEntity(webhook = true, webhookEvents = {"CREATE"})` |
| `@FeatureGuard(max = 100)` | `@FlashEntity(maxRecords = 100)` |

An application that still compiles against 4.x refuses to start with a message that names the entity and the replacement, because a missing annotation would otherwise be ignored and an entity would silently lose its tenant isolation. A source file that still imports one fails to compile.

### Fixes

- An entity returned by a `@FlashRoute` method no longer shows its `@FlashHidden` and `@FlashWriteOnly` attributes. It is shown as the generated routes show it. A method that returns a DTO is untouched.
- The routes annotated with `@FlashRoute` document their error format in `openapi.json`, and the schema of an entity no longer lists its hidden attributes.

---

## v3.x → v4.0.0

### Breaking Changes

#### 1. Multi-tenant applications must say where the tenant comes from

The `X-Tenant-Id` header can be set by anyone. An application with multi-tenant entities no longer starts until you choose:

- `flashapi.tenant.source=jwt-claim` or `issuer`, to read it from the verified token
- a `TenantResolver` bean of your own
- `flashapi.tenant.trust-header=true`, only if a proxy you control overwrites the header

See [multi-tenancy.md](multi-tenancy.md).

#### 2. Errors follow RFC 9457

Responses are now `application/problem+json`, with a stable `code` and a `detail` in the user's language. `status` and `error` are still there, so most clients keep working. What changed:

| Before | Now |
|--------|-----|
| `error` always in English | In the language of the request. Test `code`, not the text |
| Validation details as strings (`"price: must be positive"`) | Objects: `{"field": "price", "message": "must be positive"}` |
| Idempotency errors as `{"error": {"code", "message"}}` | Same format as the others |
| Empty body on some 400 and 405 | A problem, like the others |
| A date that cannot be read in a filter: 500 | 400 `INVALID_DATE` |

Bulk responses now have an `errors` array when items are refused.

See [error-handling.md](error-handling.md).

#### 3. Java API

- `OwnershipException`, `BulkLimitExceededException`, `ExportUnavailableException` and `FlashValidationHandler` are gone: catch `FlashApiException` and read its `code()`.
- `FlashRateLimiter` has a single method to call, `check`. `isAllowed`, `getRemainingRequests` and `cleanup` are gone. It can now be extended (see rate-limiting.md).
- `IdempotencyService` takes an `IdempotencyStore` instead of a repository.
- A `FlashEventBroadcaster` bean is now called. Before, it made every event disappear when WebSocket was enabled.
- The constructors of `RequestGate`, `BulkHandler`, `FlashExceptionHandler`, `ExportHandler`, `RelationExpander`, `FeatureGuardHandler` and `FlashWebSocketConfig` changed.

#### 4. Audit table

`flash_audit_log` has new columns. With `spring.jpa.hibernate.ddl-auto=update` there is nothing to do. Otherwise, run this before starting the new version (PostgreSQL syntax):

```sql
ALTER TABLE flash_audit_log
    ADD COLUMN tenant_id VARCHAR(255),
    ADD COLUMN correlation_id VARCHAR(64),
    ADD COLUMN ip VARCHAR(45),
    ADD COLUMN user_agent VARCHAR(255),
    ADD COLUMN delivered BOOLEAN,
    ADD COLUMN seal_number BIGINT UNIQUE,
    ADD COLUMN previous_hash VARCHAR(64),
    ADD COLUMN hash VARCHAR(64);
CREATE INDEX idx_audit_delivered ON flash_audit_log (delivered);
```

#### 5. OpenAPI and JSON

- `openapi.json` is no longer sent with `Access-Control-Allow-Origin: *`. If a page of another site reads it, allow this site in the CORS rules of your application.
- Webhooks, WebSocket events and idempotency records no longer use the `ObjectMapper` of the application. HTTP responses still do.

#### 6. Spring Boot 4

The same artifact runs on Spring Boot 3 and 4, with nothing to change on the FlashAPI side.

#### 7. PDF exports need JasperReports 7

JasperReports 6 has two known remote code execution flaws (CVE-2025-10492 and CVE-2026-6009) that will not be fixed in this version. If you export PDFs:

- Replace `jasperreports` 6 with `jasperreports`, `jasperreports-pdf` and `jasperreports-jdt` 7.0.8. With version 6, the export answers 400 and says which library is missing.
- Convert your own `.jrxml` templates: open and save each one with Jaspersoft Studio 7. Version 7 cannot read the old format.

See [pdf-templates.md](pdf-templates.md).

#### 8. Idempotency table

Idempotency keys had no effect in applications that use the starter. They work now: with `flashapi.idempotency.enabled=true` and without `ddl-auto=update`, create the `flash_idempotency_keys` table first (see [idempotency-spec.md](idempotency-spec.md)).

#### 9. Hibernate is required

FlashAPI now uses Hibernate itself, the default JPA provider of Spring Boot. Other providers, such as EclipseLink, are not supported.

#### 10. Custom services are audited

The writes of a `@FlashService` now produce the audit entries, webhooks and events that the entity enables. Before, they produced none. Auditing is on by default, so for an entity with a custom service:

- `flash_audit_log` must exist. Set `audit = false` on the entity if you do not want entries.
- If the service sends the same webhooks or events itself, remove that code or set `webhook = false` and `websocket = false`.
- Each write runs in a transaction that also holds its audit entry. If the service catches a database error to try something else, do that first attempt in a transaction of its own (`REQUIRES_NEW`).
- `delete` is preceded by a read of the record, and so is `update` with `trackFields = true`. With `FlashCrudOperations`, this is your `findById`.

Hooks, counters and soft delete do not change: see [custom-service.md](custom-service.md).

#### 11. Safer defaults

| Change | What you may have to do |
|--------|-------------------------|
| WebSocket accepts connections from the same origin only | List the others in `flashapi.websocket.allowed-origins` |
| Rate limiting no longer reads `X-Forwarded-For` | Behind a proxy, set `server.forward-headers-strategy`, or all your users share one limit |
| Only `ownerAdminRoles` can give a record to another user (403) | Use an admin account to create or transfer records for others |
| Hidden and write-only fields are out of search, filters and sorting | Sorting on one gives a 400 |
| Soft-deleted records cannot be updated (404), and no longer count in `maxRecords` | Restore a record before you change it |
| `default-page-size`, `max-page-size`, `cacheTtl` and `audit.enabled=false` are now applied | Check the values you had set |
| `contains`, `startswith` and `endswith` on a field that is not text give a 400 | It was a 500 |

---

## v1.x → v2.0.0

### Breaking Changes

#### 1. Soft-delete configuration renamed

The property `flashapi.soft-delete.column-name` has been renamed to `flashapi.soft-delete.attribute-name`.

**Before (v1.x):**
```yaml
flashapi:
  soft-delete:
    column-name: deletedAt
```

**After (v2.0.0):**
```yaml
flashapi:
  soft-delete:
    attribute-name: deletedAt
```

**Why:** The value was always a Java attribute name (e.g., `deletedAt`), not a SQL column name (e.g., `deleted_at`). The old name was misleading.

**Find and replace:**
- `column-name` → `attribute-name` in your `application.yml` or `application.properties`
- `flashapi.soft-delete.column-name` → `flashapi.soft-delete.attribute-name`

### New Features

#### ManyToOne FK resolution

You no longer need explicit FK fields for `@ManyToOne` relations. FlashAPI resolves `categoryId` in the request body automatically.

**Before (v1.x) - explicit FK field required:**
```java
@Column(name = "category_id")
private Long categoryId;

@ManyToOne
@JoinColumn(name = "category_id", insertable = false, updatable = false)
private Category category;
```

**After (v2.0.0) - just the relation:**
```java
@ManyToOne
private Category category;  // Send categoryId in the body, it just works
```

Both patterns still work. The explicit FK field is not deprecated.

#### Typed error responses

All error responses now follow a consistent format:

```json
{
  "status": 404,
  "error": "Entity not found"
}
```

If you have frontend code parsing error responses, it can now rely on the `status` and `error` fields being present on all errors.

#### Field selection

New `?fields=` query parameter for sparse fieldsets:

```
GET /api/products?fields=id,name
```

No migration needed - this is additive.

#### Lifecycle hooks

New annotations for injecting business logic at CRUD events:

```java
@Component
public class ProductHooks {
    @FlashBeforeCreate
    public void validate(Object entity, HttpServletRequest request) {
        // your logic
    }
}
```

No migration needed - this is additive.

#### Relation filters

Filter by related entity fields using dot-notation:

```
GET /api/products?category.id=5
GET /api/products?category.name.contains=Electronics
```

No migration needed - this is additive.

#### Feature guard

Record-count limits via `@FlashEntity(maxRecords = 100)`:

```java
@Entity
@FlashEntity(maxRecords = 100)
public class Product { ... }
```

No migration needed - this is additive.

#### Owner-based access control

Restrict UPDATE/DELETE to the entity owner via `@FlashSecured(ownerField)`:

```java
@FlashSecured(roles = "authenticated", ownerField = "ownerId", ownerAdminRoles = {"ADMIN"})
```

#### Auto-inject current user

Auto-set the authenticated user on CREATE via `@FlashEntity(currentUserField)`:

```java
@FlashEntity(currentUserField = "author")
```

#### Declarative counters

Auto-maintained denormalized counters via `@FlashCounter`:

```java
@FlashCounter(source = PostLike.class, relation = "post")
private int likeCount;
```

#### Principal resolver for ownership and user injection

`ownerField` and `currentUserField` now support a `FlashPrincipalResolver` bean for custom identity extraction. Without it, FlashAPI compares `auth.getName()` with entity field values - which fails silently when `getName()` returns a username but the field expects a numeric ID.

```java
@Component
public class MyPrincipalResolver implements FlashPrincipalResolver {
    @Override
    public Object resolve(Authentication auth) {
        return ((MyUserDetails) auth.getPrincipal()).getId();
    }
}
```

No migration needed - existing behavior is preserved. This is additive.

#### Annotation consolidation

`@FlashAudit`, `@FlashMultiTenant`, `@FlashWebhook`, and `@FeatureGuard` were deprecated in 2.0 and **removed in 5.0** (see [v4.x → v5.0.0](#v4x--v500)). Their functionality is consolidated into `@FlashEntity`:

| Before | After |
|--------|-------|
| `@FlashAudit(trackFields = true)` | `@FlashEntity(audit = true, trackFields = true)` |
| `@FlashMultiTenant(field = "tenantId")` | `@FlashEntity(tenantField = "tenantId")` |
| `@FlashWebhook` | `@FlashEntity(webhook = true)` |
| `@FeatureGuard(max = 100)` | `@FlashEntity(maxRecords = 100)` |

The old annotations still worked, with deprecation warnings, until 5.0.

---

## Deprecation Policy

Spring FlashAPI follows this deprecation lifecycle:

1. **Deprecated** - The old API is marked `@Deprecated(forRemoval = true)` and still works. A compiler warning is emitted. Documentation shows the replacement.
2. **Removed** - The old API is deleted in the next major version.

Deprecations are always announced in:
- The CHANGELOG (auto-generated)
- This migration guide (with before/after examples)
- The `@Deprecated` annotation in code (visible in your IDE)
