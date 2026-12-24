# Audit Trail

FlashAPI automatically records every create, update, and delete operation in a dedicated audit table. Entries capture who changed what, when, and (optionally) field-level diffs with old/new values.

---

## Quick Start

### 1. Annotate your entity

```java
@Entity
@FlashEntity(trackFields = true)
public class Invoice {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private BigDecimal amount;
    private String status;
    private String clientName;
}
```

### 2. Run your application

FlashAPI creates the `flash_audit_log` table through JPA/Hibernate DDL auto-generation. No manual migration required for development.

---

## Configuration

### application.yml

```yaml
flashapi:
  audit:
    enabled: true                # Global kill-switch (default: true)
```

### application.properties

```properties
flashapi.audit.enabled=true
```

---

## Audit on `@FlashEntity`

| Attribute     | Type    | Default | Description                                              |
|---------------|---------|---------|----------------------------------------------------------|
| `audit`       | boolean | `true`  | Enable/disable audit for this entity                     |
| `trackFields` | boolean | `false` | Record field-level diffs (old value / new value per field)|

```java
// Audit enabled, but no field diffs
@FlashEntity
public class Customer { ... }

// Audit with field-level change tracking
@FlashEntity(trackFields = true)
public class Invoice { ... }

// Audit explicitly disabled
@FlashEntity(audit = false)
public class TemporaryLog { ... }
```

---

## What Gets Recorded

### Without `trackFields` (default)

One row per operation:

```json
{
  "entityType": "Invoice",
  "entityId": "42",
  "action": "UPDATE",
  "field": null,
  "oldValue": null,
  "newValue": null,
  "performedBy": "john.doe",
  "timestamp": "2026-03-20T14:22:00Z"
}
```

### With `trackFields = true`

One row per changed field:

```json
[
  {
    "entityType": "Invoice",
    "entityId": "42",
    "action": "UPDATE",
    "field": "status",
    "oldValue": "DRAFT",
    "newValue": "SENT",
    "performedBy": "john.doe",
    "timestamp": "2026-03-20T14:22:00Z"
  },
  {
    "entityType": "Invoice",
    "entityId": "42",
    "action": "UPDATE",
    "field": "amount",
    "oldValue": "150.00",
    "newValue": "175.50",
    "performedBy": "john.doe",
    "timestamp": "2026-03-20T14:22:00Z"
  }
]
```

---

## Querying Audit History via the API

### Endpoint

```
GET /api/{entity-path}/{id}/history
```

### Example

```bash
curl -s http://localhost:8080/api/invoices/42/history | jq .
```

**Response (200 OK):**

```json
{
  "data": [
    {
      "action": "UPDATE",
      "entityType": "Invoice",
      "entityId": "42",
      "timestamp": "2026-03-20T15:30:00Z",
      "performedBy": "admin",
      "changes": {
        "status": { "from": "DRAFT", "to": "PAID" },
        "amount": { "from": "100.00", "to": "175.50" }
      }
    },
    {
      "action": "CREATE",
      "entityType": "Invoice",
      "entityId": "42",
      "timestamp": "2026-03-20T10:00:00Z",
      "performedBy": "john.doe",
      "changes": null
    }
  ]
}
```

Field-level changes are **grouped by operation** (same action + timestamp + performedBy) into a single entry with a `changes` object mapping each field to `{from, to}`. Operations without field tracking (e.g., CREATE, DELETE) have `changes: null`.

A change made by an AI agent also has `"via": "mcp: <client>"`, next to the user the agent works for, and `, approved` at the end when a person confirmed it. See [AI Agents](mcp.md).

Entries are always ordered **most recent first**.

Returns `400 Bad Request` if audit is not enabled for the entity.

---

## Querying Audit Data Directly

The `flash_audit_log` table is a standard JPA entity. You can query it with JPQL, Criteria API, or native SQL.

### Native SQL examples

```sql
-- All changes to Invoice #42
SELECT * FROM flash_audit_log
WHERE entity_type = 'Invoice' AND entity_id = '42'
ORDER BY timestamp DESC;

-- All deletes performed by a user in the last 24 hours
SELECT * FROM flash_audit_log
WHERE performed_by = 'john.doe'
  AND action = 'DELETE'
  AND timestamp > NOW() - INTERVAL '24 hours';

-- Count of operations per entity type (monitoring dashboard)
SELECT entity_type, action, COUNT(*)
FROM flash_audit_log
GROUP BY entity_type, action;
```

### Spring Data JPA repository (custom)

```java
public interface AuditEntryRepository extends JpaRepository<AuditEntry, Long> {

    List<AuditEntry> findByEntityTypeAndEntityIdOrderByTimestampDesc(
            String entityType, String entityId);

    List<AuditEntry> findByPerformedByAndTimestampAfter(
            String user, Instant since);

    @Query("SELECT a FROM AuditEntry a WHERE a.action = :action AND a.timestamp BETWEEN :from AND :to")
    List<AuditEntry> findByActionInRange(
            @Param("action") AuditAction action,
            @Param("from") Instant from,
            @Param("to") Instant to);
}
```

The `AuditEntry` entity is in package `io.github.hackermanme.flashapi.audit`. Import it directly in your repositories/services.

---

## Integrating with Spring Security

FlashAPI resolves the current user automatically via `SecurityContextHolder`:

```java
Authentication auth = SecurityContextHolder.getContext().getAuthentication();
return auth.getName(); // stored as performedBy
```

### Behavior matrix

| Condition                                    | `performedBy` value |
|----------------------------------------------|---------------------|
| Spring Security on classpath + authenticated | `auth.getName()`    |
| Spring Security on classpath + anonymous     | `"anonymous"`       |
| Spring Security not on classpath             | `"anonymous"`       |

### Typical Spring Security setup

```java
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/**").authenticated()
            )
            .httpBasic(Customizer.withDefaults());
        return http.build();
    }
}
```

With this configuration, every audit entry records the authenticated principal name automatically.

### Custom user resolution

If you need a different strategy (e.g., extract from a JWT claim or a custom header), override the resolution by providing a bean that sets the SecurityContext before FlashAPI's handler runs. A servlet filter is the cleanest approach:

```java
@Component
public class TenantUserFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res,
                                    FilterChain chain) throws ServletException, IOException {
        String user = req.getHeader("X-User-Id"); // your custom header
        if (user != null) {
            var auth = new UsernamePasswordAuthenticationToken(user, null, List.of());
            SecurityContextHolder.getContext().setAuthentication(auth);
        }
        chain.doFilter(req, res);
    }
}
```

---

## Sending Entries to a Central Service

The table is always written first, in the same transaction as the change. When a sink is declared, a background task then copies the entries to it, every 5 seconds. If the sink is down, entries wait in the table and are sent when it comes back.

### Over HTTP

```yaml
spring:
  application:
    name: payroll
flashapi:
  audit:
    http:
      url: https://audit.internal/entries
      authorization: Bearer ${AUDIT_TOKEN}
```

FlashAPI posts up to 200 entries at a time and expects a 2xx answer:

```json
{
  "source": "payroll",
  "entries": [
    { "id": 812, "entityType": "Invoice", "entityId": "42", "action": "UPDATE", "field": "status",
      "oldValue": "DRAFT", "newValue": "SENT", "performedBy": "alice", "timestamp": "2026-12-12T09:30:00Z",
      "tenantId": "acme", "correlationId": "8f14e45f", "ip": "10.0.0.7", "userAgent": "Mozilla/5.0" }
  ]
}
```

### Anywhere else

Declare an `AuditSink` bean. For Kafka:

```java
@Bean
AuditSink kafkaAudit(KafkaTemplate<String, AuditEntry> kafka) {
    return entries -> {
        var sends = entries.stream()
                .map(entry -> kafka.send("audit", entry.getEntityId(), entry))
                .toList();
        for (var send : sends) send.get(10, TimeUnit.SECONDS); // fails when the broker did not confirm
    };
}
```

### What to expect

- An entry can arrive twice, when the application stops between the sending and the recording of it. The pair `source` + `id` identifies it.
- The sink must throw when it did not store the entries, and only then: a batch it refuses is sent again until accepted, and the following ones wait behind it.
- Entries carry the old and new values of your data. Treat the central service accordingly.
- `delivered` is `true` once an entry has been sent. Archive only those.
- Entries written before a sink was declared are not sent.

---

## Detecting Tampering

Set a secret, and each entry gets a seal computed from its content and from the seal before it:

```yaml
flashapi:
  audit:
    chain-secret: ${AUDIT_CHAIN_SECRET}
```

Someone who can write to the database but does not have the secret cannot change, remove or insert a sealed entry without breaking the chain. To check it:

```
GET /api/audit/verify
```

```json
{
  "valid": true,
  "checked": 15230,
  "first": 1,
  "head": { "number": 15230, "hash": "5d41402abc4b2a76b9719d911017c592..." },
  "unsealed": 0
}
```

| Member | Meaning |
|--------|---------|
| `valid` | Every seal matches, with none missing between `first` and `head` |
| `brokenAt` | Number of the first seal that does not match, when `valid` is false |
| `first` | Oldest seal in the table. Above 1, older entries were archived, or deleted |
| `head` | Last seal. Store it somewhere else after each check |
| `unsealed` | Entries waiting for their seal, normally a few seconds |

The endpoint needs the `ADMIN` role, or the one set in `flashapi.audit.verify-permission`. It reads the whole table: call it from a nightly job rather than from a page.

**Keep the head outside the database.** Deleting the latest entries, or removing their seal so that they get a new one, leaves a chain that is valid but ends differently. Compare with the head you stored: the entry with that number must still have that hash. With a sink, the central copy has the seals too.

Entries are sealed in the background, within about 5 seconds. Before that, they are not protected. Changing the secret breaks the chain of the existing entries.

---

## Storage Considerations

The audit table grows proportionally to write traffic. With `trackFields = true`, a single UPDATE touching N fields produces N rows.

### Growth estimation

| Scenario                      | Rows/day (approx)       |
|-------------------------------|-------------------------|
| 100 creates/day, no tracking | 100                     |
| 100 updates/day, 3 fields avg, trackFields=true | 300   |
| 1000 mixed ops/day, trackFields=true | 2,000-5,000     |

### Mitigation strategies

1. **Disable field tracking** for high-churn entities where diffs are not needed:

   ```java
   @FlashEntity(trackFields = false)
   public class EventLog { ... }
   ```

2. **Partition by timestamp** (PostgreSQL example):

   ```sql
   CREATE TABLE flash_audit_log (
       id BIGSERIAL,
       entity_type VARCHAR(100) NOT NULL,
       entity_id VARCHAR(255) NOT NULL,
       action VARCHAR(10) NOT NULL,
       field VARCHAR(100),
       old_value TEXT,
       new_value TEXT,
       performed_by VARCHAR(100) NOT NULL,
       timestamp TIMESTAMPTZ NOT NULL
   ) PARTITION BY RANGE (timestamp);

   CREATE TABLE flash_audit_log_2026_q1 PARTITION OF flash_audit_log
       FOR VALUES FROM ('2026-01-01') TO ('2026-04-01');
   ```

3. **Archive old entries** with a scheduled job:

   ```sql
   -- Move entries older than 90 days to archive
   INSERT INTO flash_audit_log_archive SELECT * FROM flash_audit_log WHERE timestamp < NOW() - INTERVAL '90 days';
   DELETE FROM flash_audit_log WHERE timestamp < NOW() - INTERVAL '90 days';
   ```

4. **Disable audit globally** for load-testing or bulk imports:

   **application.yml:**
   ```yaml
   flashapi:
     audit:
       enabled: false
   ```

   **application.properties:**
   ```properties
   flashapi.audit.enabled=false
   ```

---

## Audit Table Schema

Table: `flash_audit_log`

| Column         | Type         | Nullable | Description                                         |
|----------------|--------------|----------|-----------------------------------------------------|
| `id`           | BIGINT (PK)  | No       | Auto-generated primary key                          |
| `entity_type`  | VARCHAR(100) | No       | Entity class simple name                            |
| `entity_id`    | VARCHAR(255) | No       | Primary key value (always stored as String)         |
| `action`       | VARCHAR(10)  | No       | `CREATE`, `UPDATE`, or `DELETE`                     |
| `field`        | VARCHAR(100) | Yes      | Changed field name (only with `trackFields`)        |
| `old_value`    | TEXT         | Yes      | Previous value as string                            |
| `new_value`    | TEXT         | Yes      | New value as string                                 |
| `performed_by` | VARCHAR(100) | No       | Username who performed the operation                |
| `timestamp`    | TIMESTAMP    | No       | When the operation occurred                         |
| `tenant_id`    | VARCHAR(255) | Yes      | Tenant of the request                               |
| `correlation_id` | VARCHAR(64) | Yes     | Same id as in the logs (see [observability.md](observability.md)) |
| `ip`           | VARCHAR(45)  | Yes      | Address of the client. Behind a proxy, set `server.forward-headers-strategy` |
| `user_agent`   | VARCHAR(255) | Yes      | Cut at 255 characters. Starts with `mcp: ` for an AI agent |
| `delivered`    | BOOLEAN      | Yes      | Whether the sink received it, null without a sink   |
| `seal_number`, `previous_hash`, `hash` | BIGINT, VARCHAR(64) ×2 | Yes | Seal, see [Detecting Tampering](#detecting-tampering) |

The history endpoint does not show the address and the user agent: they are personal data, for the people who run the application.

**Indexes:**
- `idx_audit_entity` on `(entity_type, entity_id)` -- fast history lookups
- `idx_audit_timestamp` on `(timestamp)` -- range queries, archival
- `idx_audit_delivered` on `(delivered)` -- entries waiting for the sink
- unique on `(seal_number)`

Coming from 3.x with a managed schema, run the [migration script](migration.md#4-audit-table).

---

## Important Behaviors

- Audit runs in the **same transaction** as the CRUD operation. A rollback reverts both the data change and the audit entry.
- Entity IDs are stored as strings regardless of their Java type (`Long`, `UUID`, `String`). This keeps the schema type-agnostic.
- FlashAPI never deletes audit entries, and never changes what they say. It only updates their delivery and seal columns.
- The `trackFields` diff compares all visible fields. Fields annotated with `@FlashHidden` or `@FlashWriteOnly` are excluded.
- Soft deletes are recorded as `DELETE` actions; restores are recorded as `UPDATE` actions.

---

## Auto-fill `@CreatedBy` / `@LastModifiedBy`

FlashAPI automatically fills fields annotated with Spring Data's `@CreatedBy` and `@LastModifiedBy` from the authenticated user in the `SecurityContextHolder`. No `AuditorAware` bean or `@EnableJpaAuditing` required.

### How it works

When FlashAPI processes a `create()` or `update()` operation:

1. It checks if Spring Security is on the classpath
2. It reads `SecurityContextHolder.getContext().getAuthentication().getName()`
3. It sets the value on any `String` field annotated with `@CreatedBy` (on create) or `@LastModifiedBy` (on create and update)

### Example

```java
@MappedSuperclass
public abstract class BaseEntity {

    @CreatedBy
    @Column(updatable = false)
    private String createdBy;

    @LastModifiedBy
    private String updatedBy;
}
```

When a user authenticated as `admin@ecole.com` creates an entity via `POST /api/eleves`:
- `createdBy` → `"admin@ecole.com"`
- `updatedBy` → `"admin@ecole.com"`

When the same user updates via `PUT /api/eleves/{id}`:
- `createdBy` → unchanged
- `updatedBy` → `"admin@ecole.com"`

### Conditions

| Condition | Behavior |
|-----------|----------|
| Spring Security absent | Fields stay untouched (use `@PrePersist` defaults) |
| No authentication (anonymous) | Fields stay untouched |
| User authenticated | Fields filled with `authentication.getName()` |

This works with any Spring Security authentication mechanism (JWT, OAuth2, session, LDAP).

---

## FAQ

**Q: Can I disable audit for a single entity without disabling it globally?**

Yes. Use `@FlashEntity(audit = false)` on that entity. The global `flashapi.audit.enabled` property is a kill-switch; per-entity annotation takes precedence when the global flag is `true`.

**Q: Does audit impact performance?**

Minimally. Each audit entry is a simple `INSERT` within the existing transaction. No extra round-trips or external calls. With `trackFields = true`, performance depends on the number of fields changed per update.

**Q: Can I change the table name?**

No, it is always `flash_audit_log`. The `flashapi.audit.table-name` property was never applied and is deprecated. A Hibernate `PhysicalNamingStrategy` can rename it.

**Q: What happens if Spring Security is not on the classpath?**

FlashAPI catches `NoClassDefFoundError` and falls back to `"anonymous"`. No configuration needed.

**Q: Are audit entries queryable from the auto-generated REST endpoints?**

No. Audit entries are only exposed through the `/history` sub-resource endpoint. They are not a `@FlashEntity` and do not get their own CRUD routes. Use direct JPA queries for advanced access.

**Q: How do I audit only specific operations (e.g., only DELETEs)?**

FlashAPI audits all operations when enabled. To selectively audit, disable FlashAPI audit and implement your own listener using the `AuditService` class directly in a custom `@FlashService`.

**Q: Does audit work with soft delete?**

Yes. A soft delete records a `DELETE` action. A restore records an `UPDATE` action. The audit trail fully captures the soft-delete lifecycle.
