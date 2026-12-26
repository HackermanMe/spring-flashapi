# Oracle Database

FlashAPI reads and writes through JPA, so it uses the Oracle support of Hibernate. Nothing in the library is specific to a database. Oracle is not part of the automated tests: run yours against the version you deploy on.

## Configuration

```yaml
spring:
  datasource:
    url: jdbc:oracle:thin:@localhost:1521:ORCL
    username: flashapi_user
    driver-class-name: oracle.jdbc.OracleDriver
```

Hibernate finds the dialect by itself.

## Identifiers From a Sequence

```java
@Entity
@FlashEntity
public class Invoice {
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "invoice_seq")
    @SequenceGenerator(
        name = "invoice_seq",
        sequenceName = "invoice_sequence",
        allocationSize = 50
    )
    private Long id;
}
```

```sql
CREATE SEQUENCE invoice_sequence START WITH 1 INCREMENT BY 50;
```

`INCREMENT BY` must be the `allocationSize`. Hibernate asks the sequence once for 50 inserts, and takes the numbers in between for itself. With another increment, two records can get the same identifier (`ORA-00001`).

| Strategy | Notes |
|----------|-------|
| `SEQUENCE` | Recommended: one call for many inserts |
| `IDENTITY` | Oracle 12c and later. One call for each insert |
| `TABLE` | Works everywhere, slow |
| `UUID` | No sequence |

## Indexes

Filters and lists are only as fast as the columns they use. Index the tenant and the deletion date:

```sql
CREATE INDEX idx_customer_tenant ON customer(tenant_id);
CREATE INDEX idx_customer_deleted ON customer(deleted_at);
```

## Problems

| Message | What to do |
|---------|------------|
| `ORA-02289: sequence does not exist` | Create the sequence, or check its name and its schema |
| `ORA-00001: unique constraint violated` on the identifier | Give the sequence the increment of `allocationSize` |

## See Also

- [Best Practices](best-practices.md)
- [Multi-Tenancy](multi-tenancy.md)
