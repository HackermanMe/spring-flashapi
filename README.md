<p align="center">
  <img src="docs/assets/logo1.svg" alt="Spring FlashAPI" width="400"/>
</p>

<p align="center">
  <strong>The REST API framework built for production SaaS.</strong><br>
  Multi-tenant • Audit Trail • Exports • Real-time • Owner Security
</p>

<p align="center">
  <a href="https://github.com/HackermanMe/spring-flashapi/actions"><img src="https://img.shields.io/github/actions/workflow/status/HackermanMe/spring-flashapi/ci.yml?branch=main&style=flat-square&logo=github" alt="CI"></a>
  <a href="https://github.com/HackermanMe/spring-flashapi/blob/main/LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue?style=flat-square" alt="License"></a>
  <img src="https://img.shields.io/badge/Java-21%2B-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21+">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.2%2B%20%7C%204.x-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3.2+ and 4.x">
</p>

---

## Stop re-implementing the same features on every project

Every production REST API needs:
- ✅ **Multi-tenancy** - automatic data isolation per customer
- ✅ **Complete audit trail** - who changed what, when, with full history
- ✅ **Idempotency keys** - prevent duplicate requests (double-click, network retry)
- ✅ **Export to Excel/PDF** - business users demand it
- ✅ **Real-time updates** - WebSocket events on data changes
- ✅ **Owner-based security** - users can only modify their own resources
- ✅ **Rate limiting** - protect your API from abuse
- ✅ **Soft delete** - never lose data, always recoverable

**FlashAPI gives you all of this out of the box** - no custom code, just annotations.

---

## A production-ready API in 3 annotations

```java
@Entity
@FlashEntity(audit = true, softDelete = true, tenantField = "tenantId", currentUserField = "author")
@FlashSecured(ownerField = "author", ownerAdminRoles = "ADMIN")
public class Invoice {
    @Id @GeneratedValue
    private Long id;
    
    @ManyToOne
    private User author;  // Owner-based security
    
    private String tenantId;  // Multi-tenant isolation
    
    private BigDecimal amount;
    private String status;
    private LocalDateTime deletedAt;  // Soft delete
}
```

**You instantly get:**
```bash
POST   /api/invoices              # Auto-inject author + tenant
GET    /api/invoices              # Every invoice of your tenant
GET    /api/invoices/{id}         # 404 if it belongs to another tenant
PUT    /api/invoices/{id}         # Owner or ADMIN only
DELETE /api/invoices/{id}         # Owner or ADMIN only, soft delete with restore
GET    /api/invoices/{id}/history # Complete audit trail
GET    /api/invoices/export?format=pdf  # Instant PDF export
GET    /api/invoices/stats?groupBy=status&metrics=sum:total  # Figures for a dashboard
```

`ownerField` protects writes, not reads: every user of the tenant who may read invoices sees all of them. Add `ownerReads = true` to show each user only their own. See [Security](docs/security.md#owner-based-access-control).

**WebSocket real-time:**
```javascript
ws://localhost:8080/api/ws
→ { type: "ENTITY_CREATED", entity: "Invoice", data: {...} }
```

---

## Why FlashAPI?

### The hidden cost of "just write it yourself"

When you start a new Spring Boot project, you write:
1. **Repositories** → boilerplate
2. **Services** → boilerplate + business logic
3. **Controllers** → boilerplate + request/response mapping
4. **DTOs** → endless mapping code
5. **Pagination** → reinvent the wheel
6. **Filtering** → parse query params manually
7. **Exports** → POI/Jasper integration from scratch
8. **Audit** → custom interceptors + database design
9. **Multi-tenancy** → filters everywhere, easy to mess up
10. **Security** → repetitive authorization logic

**Result:** 2-3 weeks before your first real feature.

### FlashAPI eliminates steps 1-10

```java
// This is your ENTIRE backend for a multi-tenant invoice system
@Entity
@FlashEntity(audit = true, tenantField = "tenantId")
@FlashSecured(ownerField = "author")
public class Invoice { /* fields */ }
```

No repositories. No services. No controllers. No DTOs.  
Just your domain model with production-grade features built-in.

---

## FlashAPI vs Spring Data REST

| Feature | Spring Data REST | FlashAPI |
|---------|------------------|----------|
| **Philosophy** | Prototype tool | Production framework |
| **Best for** | Admin panels, POCs | Production SaaS APIs |
| CRUD auto-generation | ✅ | ✅ |
| Pagination & sorting | ✅ | ✅ |
| **Multi-tenancy (tenantField)** | ❌ | ✅ |
| **Audit trail with history** | ❌ | ✅ |
| **Owner-based security** | ❌ | ✅ |
| **Export CSV/Excel/PDF** | ❌ | ✅ |
| **Soft delete + restore** | ❌ | ✅ |
| **Rate limiting** | ❌ | ✅ |
| **Bulk operations** | ❌ | ✅ |
| **WebSocket real-time** | ❌ | ✅ |
| **MCP server for AI agents** | ❌ | ✅ |
| **Webhooks** | ❌ | ✅ |
| **Full-text search** | ❌ | ✅ |
| **Field selection** | ❌ | ✅ |
| **Declarative counters** | ❌ | ✅ |
| **Feature guard (SaaS plans)** | ❌ | ✅ |
| **Lifecycle hooks** | ❌ | ✅ |
| **Custom templates (PDF)** | ❌ | ✅ |

**When to use Spring Data REST:**
- Internal admin panels
- Rapid prototyping
- Simple CRUD with no business logic

**When to use FlashAPI:**
- Production SaaS APIs
- Multi-tenant applications
- Compliance/audit requirements
- Need exports, real-time, complex security

📘 **[Detailed comparison guide](docs/vs-spring-data-rest.md)**

---

## Quick Start

### 1. Add the dependency

```xml
<dependency>
    <groupId>io.github.hackermanme</groupId>
    <artifactId>spring-flashapi</artifactId>
    <version>6.0.0</version> <!-- x-release-please-version -->
</dependency>
```

### 2. Enable FlashAPI & annotate your entities

Get a complete production-ready API instantly:

- **Zero boilerplate** - annotate your entity, get a full CRUD API
- **Progressive disclosure** - FlashAPI recedes as you define your own services or controllers
- **Dynamic filtering** - `?price.gte=100&name.contains=phone` with 11 operators
- **Relation filters** - filter by joined entities (e.g., `?category.id=1`)
- **Full-text search** - `?search=laptop` across all String fields
- **Pagination & sorting** - `?page=0&size=20&sort=name,asc`
- **Export** - CSV, Excel, and PDF with one query param (`?format=csv`)
- **Bulk operations** - batch create, update, delete with per-item error reporting
- **Relations & expand** - automatic FK resolution from `categoryId` in body, `?expand=category,tags` to include related entities
- **Field selection** - `?fields=id,name` for sparse fieldsets (reduce payload size)
- **Typed errors** - production-ready error responses with proper HTTP status codes
- **Intelligent caching** - transparent response caching with auto-invalidation on writes
- **Rate limiting** - per-IP token bucket, configurable per entity
- **WebSocket real-time** - live CRUD events via raw WebSocket at `/api/ws`
- **OpenAPI documentation** - auto-generated spec + Swagger UI at `/api/docs` (includes custom controllers)
- **Soft delete** - timestamp-based with restore endpoint
- **Audit trail** - who changed what, when, with field-level diffs
- **Field visibility** - `@FlashReadOnly`, `@FlashWriteOnly`, `@FlashHidden`, `@FlashExportExclude`
- **Lookup field** - use UUID or any unique field in URLs instead of exposing auto-increment IDs
- **Custom services** - implement `FlashCrudOperations<T, ID>` to add business logic
- **Authorization** - `@FlashSecured` for role-based and owner-based endpoint access control
- **Auto-inject user** - `currentUserField` auto-sets the authenticated user on CREATE, stripped from body
- **Principal resolver** - `FlashPrincipalResolver` for custom identity extraction (works with `ownerField` and `currentUserField`)
- **Declarative counters** - `@FlashCounter` for auto-maintained denormalized counts (likes, comments)
- **Feature guard** - `maxRecords` for record-count limits with dynamic `PlanLimitResolver`
- **Multi-tenancy** - `tenantField` for automatic data isolation per tenant
- **Webhooks** - `webhook` for real-time event notifications to external systems
- **Lifecycle hooks** - `@FlashBeforeCreate`, `@FlashAfterUpdate`, etc. for injecting business logic at CRUD events
- **Spring Security aware** - audit resolves current user automatically
- **AI agents** - `flashapi.mcp.enabled=true` turns entities into MCP tools with the rights of the user, dry runs, and a person who approves deletes ([details](docs/mcp.md))
- **Private records** - `ownerReads = true` shows each user only their own
- **Type-safe IDs** - supports Long, Integer, UUID, String

## Quick Start

### 1. Add the dependency

```xml
<dependency>
    <groupId>io.github.hackermanme</groupId>
    <artifactId>spring-flashapi</artifactId>
    <version>6.0.0</version> <!-- x-release-please-version -->
</dependency>
```

### 2. Enable FlashAPI

```java
@SpringBootApplication
@EnableFlashApi
public class MyApp {
    public static void main(String[] args) {
        SpringApplication.run(MyApp.class, args);
    }
}
```

### 3. Annotate your entities

```java
@Entity
@FlashEntity(softDelete = true, audit = true, trackFields = true)
public class User {

    @Id @GeneratedValue
    @FlashReadOnly
    private Long id;

    private String email;

    @FlashWriteOnly
    private String password;

    @FlashReadOnly
    private LocalDateTime createdAt;

    @FlashHidden
    private String internalToken;
}
```

### 4. Run your app

```bash
./mvnw spring-boot:run
```

## Progressive Disclosure

FlashAPI follows a simple philosophy: **provide everything, recede when you take over.**

| Level | You write | FlashAPI handles |
|-------|-----------|-----------------|
| **1. Zero config** | `@FlashEntity` on your class | Everything |
| **2. Custom service** | A `@FlashService` bean | Routes, filters, exports, permissions, audit, webhooks, cache |
| **3. Custom route** | A controller method with `@FlashRoute` | Tenant, permissions, limits, errors |

At every level, `FlashOperations` gives your code the generated behaviour: hooks, audit, webhooks, soft delete and cache.

```java
@FlashRoute(entity = Order.class, operation = CrudOperation.UPDATE)
@PostMapping("/api/orders/{id}/ship")
public Order ship(@PathVariable Long id) {
    return flash.update(Order.class, id, Map.of(), order -> order.setStatus(SHIPPED));
}
```

See [Custom Services](docs/custom-service.md).

---

## Search

All list endpoints support full-text search across String fields:

```
GET /api/products?search=laptop
```

Combine with filters, sort, and pagination:

```
GET /api/products?search=pro&price.gte=500&sort=name,asc&page=0&size=10
```

## Filtering

All list endpoints support dynamic filtering:

| Operator | Example | Description |
|----------|---------|-------------|
| `eq` | `?status=active` | Equals (default) |
| `neq` | `?status.neq=archived` | Not equals |
| `gt` / `gte` | `?price.gte=100` | Greater than (or equal) |
| `lt` / `lte` | `?stock.lte=10` | Less than (or equal) |
| `contains` | `?name.contains=phone` | Case-insensitive contains |
| `startswith` | `?name.startswith=sam` | Starts with |
| `endswith` | `?email.endswith=@gmail.com` | Ends with |
| `isnull` | `?deletedAt.isnull=true` | Is null |
| `in` | `?status.in=active,pending` | In list |

## Export

Every entity with LIST access automatically gets an export endpoint:

```
GET /api/products/export?format=csv
GET /api/products/export?format=xlsx
GET /api/products/export?format=pdf
```

All filters and sorting apply to exports too:

```
GET /api/products/export?format=csv&price.gte=100&sort=name,asc
```

| Format | Dependency required | Description |
|--------|-------------------|-------------|
| CSV | None | Always available, UTF-8 with BOM |
| XLSX | `org.apache.poi:poi-ooxml` | Streaming Excel (constant memory) |
| PDF | `net.sf.jasperreports`: `jasperreports`, `jasperreports-pdf`, `jasperreports-jdt` 7 | Auto-generated table or custom template |

### PDF with custom JasperReports templates

Place a `.jrxml` file matching your entity path in `classpath:flashapi/reports/`:

```
src/main/resources/flashapi/reports/products.jrxml
```

FlashAPI will use your template and feed it the filtered data. If no template exists, a clean table layout is generated dynamically.

Available parameters in your template:
- `ENTITY_NAME` - the entity name (e.g., "Product")
- `RECORD_COUNT` - total number of records in this export

### Configuration

```yaml
flashapi:
  export:
    max-rows: 0         # 0 = unlimited, set a cap to prevent abuse
    reports-path: flashapi/reports  # classpath location for .jrxml templates
```

## WebSocket Real-Time Events

Add `spring-boot-starter-websocket` and FlashAPI automatically broadcasts CRUD events:

```javascript
const ws = new WebSocket("ws://localhost:8080/api/ws");
ws.onopen = () => ws.send(JSON.stringify({ action: "subscribe", topic: "/topic/entities" }));
ws.onmessage = (e) => console.log(JSON.parse(e.data));
// → { type: "ENTITY_CREATED", entity: "Product", data: {...}, timestamp: "..." }
```

Events: `ENTITY_CREATED`, `ENTITY_UPDATED`, `ENTITY_DELETED`, `ENTITY_RESTORED`.
Topics: `/topic/entities` (all) or `/topic/{entity}` (specific, lowercase).

See [WebSocket docs](docs/websocket.md) for configuration and security.

## Configuration

Use `application.yml` or `application.properties` - both work identically.

**application.yml:**

```yaml
flashapi:
  base-path: /api
  default-page-size: 20
  max-page-size: 100
  audit:
    enabled: true
  soft-delete:
    column-name: deletedAt
  export:
    max-rows: 0
    reports-path: flashapi/reports
  bulk:
    max-items: 100
  websocket:
    enabled: true
```

**application.properties:**

```properties
flashapi.base-path=/api
flashapi.default-page-size=20
flashapi.max-page-size=100
flashapi.audit.enabled=true
flashapi.soft-delete.column-name=deletedAt
flashapi.export.max-rows=0
flashapi.export.reports-path=flashapi/reports
flashapi.bulk.max-items=100
flashapi.websocket.enabled=true
```

## Documentation

| Guide | Description |
|-------|-------------|
| [Getting Started](docs/getting-started.md) | Installation and first steps |
| [Annotations](docs/annotations.md) | Full annotation reference |
| [Custom Services](docs/custom-service.md) | Taking control of business logic |
| [Figures](docs/stats.md) | Counts, sums and averages per group, for dashboards |
| [Export](docs/export.md) | CSV, Excel, and PDF export, report datasets, background exports |
| [Import](docs/import.md) | CSV and Excel import with template, dry run and error report |
| [Bulk Operations](docs/bulk.md) | Batch create, update, delete |
| [Relations & Expand](docs/relations.md) | Include related entities in responses, automatic FK resolution |
| [Field Selection](docs/field-selection.md) | Sparse fieldsets with `?fields=` query parameter |
| [Error Handling](docs/error-handling.md) | HTTP status codes, error formats, and validation |
| [Relation Filters](docs/relation-filters.md) | Filter by joined entities (`?category.id=5`) |
| [Lifecycle Hooks](docs/lifecycle-hooks.md) | Inject business logic at CRUD events |
| [Cache](docs/cache.md) | Intelligent response caching |
| [Rate Limiting](docs/rate-limiting.md) | Per-IP rate limiting |
| [Running Several Instances](docs/scaling.md) | Sharing limits, cache and events through Redis or the database |
| [Native Image](docs/native-image.md) | Building a GraalVM executable |
| [Observability](docs/observability.md) | Correlation id, metrics per entity and operation, traces |
| [Feature Guard](docs/feature-guard.md) | Record-count limits & SaaS plan enforcement |
| [Search](docs/search.md) | Full-text search across fields |
| [OpenAPI](docs/openapi.md) | Auto-generated Swagger UI & spec |
| [Security](docs/security.md) | @FlashSecured role-based authorization |
| [AI Agents](docs/mcp.md) | MCP server, dry run, approvals |
| [Current User Field](docs/current-user-field.md) | Auto-inject authenticated user into entities |
| [Counters](docs/counters.md) | Declarative denormalized counters (`@FlashCounter`) |
| [Multi-Tenancy](docs/multi-tenancy.md) | Automatic data isolation per tenant |
| [WebSocket](docs/websocket.md) | Real-time CRUD events via raw WebSocket |
| [Webhooks](docs/webhooks.md) | Event notifications on data changes |
| [Cookbook](docs/cookbook.md) | CORS, security, Docker, monitoring, recipes |
| [Soft Delete](docs/soft-delete.md) | Timestamp-based soft delete |
| [Audit Trail](docs/audit.md) | Change tracking and history |
| [Configuration](docs/configuration.md) | All available properties |
| [Migration Guide](docs/migration.md) | Upgrading between major versions |
| [Progressive Disclosure](docs/progressive-disclosure.md) | The framework philosophy |

## Requirements

- Java 21+
- Spring Boot 3.2+ or 4.x ([tested versions](docs/getting-started.md#requirements))
- Spring Data JPA (Hibernate or any JPA provider)

## Building from source

```bash
git clone https://github.com/HackermanMe/spring-flashapi.git
cd spring-flashapi
./mvnw verify
```

## Contributing

Contributions are welcome! Please open an issue first to discuss what you'd like to change.

## License

[Apache License 2.0](LICENSE)
