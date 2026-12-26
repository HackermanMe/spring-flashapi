# Audit Strategies

Two kinds of audit work side by side: the columns of JPA auditing, and the history kept by FlashAPI in a table of its own.

| | JPA auditing | FlashAPI history |
|---|---|---|
| Turned on by | `@EnableJpaAuditing` | On by default, `@FlashEntity(audit = false)` turns it off |
| Stored in | Columns of the entity | The `flash_audit_log` table |
| Tells | Who created the record, who changed it last | Every change, and each field with `trackFields = true` |

## JPA Auditing Alone

For a simple API that does not need the past.

```java
@Entity
@FlashEntity(audit = false)
public class Product extends BaseEntity {
    private String name;
}
```

## FlashAPI History Alone

For the full history, without columns to add.

```java
@Entity
@FlashEntity(trackFields = true)
public class Invoice {
    private BigDecimal amount;
}
```

## Both

The columns answer "who changed it last" in a list, without another query. The history answers everything else.

```java
@Entity
@FlashEntity(trackFields = true)
public class Order extends BaseEntity {
    private BigDecimal total;
}

@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class BaseEntity {
    @CreatedBy
    private String createdBy;

    @LastModifiedBy
    private String lastModifiedBy;

    @Version
    private Long version;
}
```

## Reading the History

`GET /api/orders/42/history`, latest first:

```json
{
  "data": [
    {
      "action": "UPDATE",
      "entityType": "Order",
      "entityId": "42",
      "timestamp": "2026-03-20T15:30:00Z",
      "performedBy": "admin",
      "changes": {
        "total": { "from": "100.00", "to": "150.00" }
      }
    }
  ]
}
```

The table, its indexes and how to query it are described in [Audit Trail](audit.md).
