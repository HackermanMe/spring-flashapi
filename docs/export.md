# Export (CSV, Excel, PDF)

Spring FlashAPI automatically registers an export endpoint for every `@FlashEntity` that has LIST access. No controller code needed.

## Endpoint

```
GET /api/{entity}/export?format={csv|xlsx|pdf}
```

The filters, the `search` and the `sort` of the list apply, so that a file holds what the list shows.

`fields` picks the columns, in the order given: `?format=xlsx&fields=name,price,categoryId`. The key of a relation (`categoryId`) is left out unless you ask for it. Names that cannot be exported are ignored, and when none is left the answer is a `400` with the available ones.

---

## Permissions and traceability

Export needs read access. Restrict it further with `export`:

```java
@FlashSecured(read = "STAFF", export = "ACCOUNTANT")
```

Without `export`, whoever can read can export. Every export is logged (actor, entity, row count, format, filter names) and published as a `FlashDataExportedEvent`, which also carries the filter values:

```java
@EventListener
void onExport(FlashDataExportedEvent event) {
    // store it, forward it to your SIEM...
}
```

The event is published once the file is sent. `complete()` is `false` when the export stopped halfway, and `rowCount()` is then the number of rows already read.

## Exports that are not one entity

A trial balance, a ledger, a join: declare an `ExportDataset` bean and it is served at `GET /api/exports/{id}?format=csv|xlsx|pdf`.

```java
@Bean
ExportDataset<BalanceLine> balance(LedgerRepository ledger) {
    return new ExportDataset<>() {
        public String id() { return "balance"; }
        public String title() { return "Trial balance"; }
        public String permission() { return "ACCOUNTANT"; } // or "authenticated", "permitAll"
        public Set<String> filters() { return Set.of("period"); } // any other parameter is refused
        public List<ExportColumn<BalanceLine>> columns() {
            return List.of(
                ExportColumn.code("account", BalanceLine::account),   // keeps leading zeros
                ExportColumn.text("label", BalanceLine::label),
                ExportColumn.<BalanceLine>amount("debit", BalanceLine::debit).withTotal());
        }
        public long count(Map<String, String> f) { return ledger.countLines(TenantContext.get(), f.get("period")); }
        public Stream<BalanceLine> rows(Map<String, String> f) {
            return ledger.streamLines(TenantContext.get(), f.get("period"));
        }
        public boolean emphasized(BalanceLine line) { return line.subtotal(); } // bold in XLSX and PDF
    };
}
```

FlashAPI cannot filter these rows itself: restrict them to `TenantContext.get()` and `ScopeContext.get()` in your query. When at least one entity is multi-tenant, a request without a tenant is refused with 400.

Column totals appear in XLSX and PDF files, not in CSV files, which stay plain data.

## Background exports

Large files time out behind gateways. Give FlashAPI a directory and exports above the threshold run in the background:

```yaml
flashapi:
  export:
    background:
      directory: /var/lib/myapp/exports # turns the feature on; share it between instances
      threshold: 10000                  # rows above which an export goes to the background
      retention-hours: 24               # files are deleted afterwards
      max-per-user: 3                   # running at the same time, 429 above
      threads: 2                        # per instance
```

| Request | Answer |
|---------|--------|
| `GET /api/products/export?format=xlsx` | `202 Accepted`, `Location: /api/exports/jobs/{id}` |
| `GET /api/exports/jobs` | The caller's jobs, most recent first |
| `GET /api/exports/jobs/{id}` | `status` (`RUNNING`, `DONE`, `FAILED`), `rows`, `file` once done |
| `GET /api/exports/jobs/{id}/file` | The file, `409` while it is not ready |

Only the user who started a job sees it, in the tenant they started it from. Anyone else gets `404`. Exports by anonymous visitors are always sent right away.

Tell the user when the file is ready, or has failed:

```java
@EventListener
void onExportFinished(ExportJobFinishedEvent event) {
    mailer.send(event.job().owner(), event.job().status());
}
```

If an instance stops during an export, the job is reported as `FAILED` about a minute later, by another instance or after the restart. The worker thread knows the tenant, data scopes, user and locale of the request, but there is no HTTP request there: an `ExportDataset` that reads request-scoped beans will fail.

The directory holds exported data in clear text. FlashAPI creates it readable by the application's user only; if you create it yourself, do the same.

## Company identity and languages

A `BrandingProvider` bean puts the logo, legal name, signatories and footer of the current tenant on PDF documents:

```java
@Bean
BrandingProvider branding(CompanyRepository companies) {
    return (tenantId, locale) -> companies.findById(tenantId)
            .map(c -> new Branding(c.logo(), c.legalName(), List.of(c.address(), c.taxNumber()),
                    List.of("Accountant", "Manager"), "Internal document"))
            .orElse(null); // no identity
}
```

PDF texts, dates and amounts follow the request's locale (`Accept-Language` by default). English and French are built in. For another language, or other words, define these keys in your own `messages*.properties`: `flashapi.export.{generated,filters,empty,total,page,yes,no}`, and `flashapi.{entity or dataset id}.{column}` for column labels (`flashapi.Product.price=Prix`).

Labels are used in PDF files and in datasets. CSV and XLSX exports of entities keep the Java field names as headers, so that programs can read them.

The standard PDF fonts only cover Western European characters. For other scripts, use a custom template with an embedded font.

## Quick decision guide

| Format | Best for | Size limit | Dependencies |
|--------|----------|------------|--------------|
| **CSV** | Data pipelines, large datasets, inter-system exchange | Unlimited (streamed) | None |
| **XLSX** | Business users, typed data (numbers/dates), Excel power users | ~1M rows (Excel limit) | Apache POI |
| **PDF** | Reports, printable documents, branded exports | Pages swapped to disk; slower than the others | JasperReports |

**Rules of thumb:**

- Need it fast with zero setup? **CSV.**
- End user opens it in Excel/Sheets? **XLSX** (typed cells, no import wizard).
- Goes to management or gets printed? **PDF.**
- Dataset > 100k rows? **CSV** (streaming, O(1) memory). Avoid PDF.

---

## curl examples

```bash
# Basic CSV export
curl -o products.csv "http://localhost:8080/api/products/export?format=csv"

# Excel export with filters and sorting
curl -o products.xlsx "http://localhost:8080/api/products/export?format=xlsx&price.gte=100&sort=name,asc"

# PDF export
curl -o products.pdf "http://localhost:8080/api/products/export?format=pdf"

# Export with multiple filters
curl -o filtered.csv "http://localhost:8080/api/orders/export?format=csv&status.eq=SHIPPED&createdAt.gte=2024-01-01&sort=createdAt,desc"

# Export with IN filter (multiple values)
curl -o categories.xlsx "http://localhost:8080/api/products/export?format=xlsx&category.in=ELECTRONICS,BOOKS,TOYS"

# Export the soft-deleted records
curl -o all.csv "http://localhost:8080/api/products/export?format=csv&deleted=true"

# Export with contains filter (partial text match)
curl -o search.csv "http://localhost:8080/api/products/export?format=csv&name.contains=phone&brand.startswith=Sam"

# Export with authentication header
curl -H "Authorization: Bearer <token>" -o report.pdf "http://localhost:8080/api/invoices/export?format=pdf"

# Export and check HTTP status
curl -w "\n%{http_code}" -o export.csv "http://localhost:8080/api/products/export?format=csv"
```

---

## Formats

### CSV

- **Dependency:** None (always available)
- **Content-Type:** `text/csv; charset=UTF-8`
- **Filename header:** `Content-Disposition: attachment; filename="{entity}_{timestamp}.csv"`
- UTF-8 with BOM for proper Excel recognition
- Standard RFC 4180 escaping (quotes around values containing commas or newlines)
- Streamed row by row - constant memory regardless of dataset size

### Excel (XLSX)

- **Dependency:** `org.apache.poi:poi-ooxml` (optional, must be on classpath)
- **Content-Type:** `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`
- **Filename header:** `Content-Disposition: attachment; filename="{entity}_{timestamp}.xlsx"`
- Uses streaming API (`SXSSFWorkbook`) - constant memory with a 100-row window
- Numbers, booleans and dates are typed, so that they sort and filter. Dates with a time zone are shown at the hour of the reader. Dates before 1900, which Excel does not know, are text
- A text longer than 32,767 characters, the limit of a cell, is cut: use CSV to keep it whole

#### Maven

```xml
<dependency>
    <groupId>org.apache.poi</groupId>
    <artifactId>poi-ooxml</artifactId>
    <version>5.5.1</version>
</dependency>
```

#### Gradle (Kotlin DSL)

```kotlin
implementation("org.apache.poi:poi-ooxml:5.5.1")
```

#### Gradle (Groovy DSL)

```groovy
implementation 'org.apache.poi:poi-ooxml:5.5.1'
```

### PDF

- **Dependencies:** `jasperreports`, `jasperreports-pdf` and `jasperreports-jdt`, 7.0.7 or later (optional). JasperReports 6 does not work any more: its known remote code execution flaws (CVE-2025-10492, CVE-2026-6009) have no fix in this version
- **Content-Type:** `application/pdf`
- **Filename header:** `Content-Disposition: attachment; filename="{entity}_{timestamp}.pdf"`
- The auto-generated page widens with the number of columns, so no column is cut off
- Two modes:
  - **Auto-generated layout** - clean table generated dynamically from entity metadata
  - **Custom template** - your own `.jrxml` report with full JasperReports power

#### Maven

```xml
<dependency>
    <groupId>net.sf.jasperreports</groupId>
    <artifactId>jasperreports</artifactId>
    <version>7.0.8</version>
</dependency>
<dependency>
    <groupId>net.sf.jasperreports</groupId>
    <artifactId>jasperreports-pdf</artifactId>
    <version>7.0.8</version>
</dependency>
<dependency>
    <groupId>net.sf.jasperreports</groupId>
    <artifactId>jasperreports-jdt</artifactId>
    <version>7.0.8</version>
</dependency>
```

#### Gradle (Kotlin DSL)

```kotlin
implementation("net.sf.jasperreports:jasperreports:7.0.8")
implementation("net.sf.jasperreports:jasperreports-pdf:7.0.8")
implementation("net.sf.jasperreports:jasperreports-jdt:7.0.8")
```

#### Gradle (Groovy DSL)

```groovy
implementation 'net.sf.jasperreports:jasperreports:7.0.8'
implementation 'net.sf.jasperreports:jasperreports-pdf:7.0.8'
implementation 'net.sf.jasperreports:jasperreports-jdt:7.0.8'
```

---

## Custom PDF templates

Place a `.jrxml` file in the configured reports path (default: `classpath:flashapi/reports/`):

```
src/main/resources/flashapi/reports/products.jrxml
```

The file name must match the entity path (the same value used in URLs). If your entity is available at `/api/products`, the template file is `products.jrxml`.

### How data is passed to the template

FlashAPI feeds your template one row at a time. Declare a `<field>` for each visible field of the entity you need, with its Java name and type. For a dataset, name the template after its id and the fields after its columns.

Available **parameters**:

| Parameter | Type | Description |
|-----------|------|-------------|
| `ENTITY_NAME` | `String` | Entity name (e.g., `"Product"`) |
| `RECORD_COUNT` | `Integer` | Number of records matching the filters |
| `BRANDING` | `Branding` | Identity given by your `BrandingProvider`, empty without one |

### Template discovery

1. FlashAPI checks if a `.jrxml` file exists at `{reports-path}/{entity-path}.jrxml`
2. If found: compiles and uses it
3. If not found: generates a clean table layout dynamically

This follows the FlashAPI philosophy: **provide a working default, recede when you take over.**

---

## Filtering and sorting

All existing filters apply to exports:

```
GET /api/products/export?format=csv&name.contains=phone&price.gte=100&sort=price,desc
```

The export respects:

- All filter operators: `eq`, `neq`, `gt`, `gte`, `lt`, `lte`, `contains`, `startswith`, `endswith`, `isnull`, `in`
- Sorting: `sort=field,direction` (one field)
- Soft delete visibility: `deleted=true` to export the soft-deleted records

Pagination parameters (`page`, `size`) are **ignored** - export always returns all matching records.

---

## Column rules

Exported columns follow the same visibility rules as the GET response:

| Annotation | Exported? |
|------------|-----------|
| `@FlashHidden` | No |
| `@FlashWriteOnly` | No |
| `@FlashReadOnly` | Yes |
| No annotation | Yes |

- Column order follows field declaration order in the entity class
- Column headers are the Java field names (e.g., `firstName`, `createdAt`)

---

## Configuration

### application.yml

```yaml
flashapi:
  export:
    max-rows: 0                       # 0 = unlimited; positive value caps exports
    reports-path: flashapi/reports     # classpath path for .jrxml templates
```

### application.properties

```properties
flashapi.export.max-rows=0
flashapi.export.reports-path=flashapi/reports
```

### Property reference

| Property | Default | Description |
|----------|---------|-------------|
| `flashapi.export.max-rows` | `0` | Maximum rows per export. `0` = no limit. When exceeded, the export is truncated and a warning is logged. |
| `flashapi.export.reports-path` | `flashapi/reports` | Classpath location for custom `.jrxml` templates. |

### Configuration examples

**Limit exports to 10,000 rows:**

```yaml
# application.yml
flashapi:
  export:
    max-rows: 10000
```

```properties
# application.properties
flashapi.export.max-rows=10000
```

**Custom reports directory:**

```yaml
# application.yml
flashapi:
  export:
    reports-path: reports/jasper
```

```properties
# application.properties
flashapi.export.reports-path=reports/jasper
```

---

## Error responses

| Case | HTTP Status | Message |
|------|-------------|---------|
| Missing `format` param | 400 | Invalid or missing 'format' parameter |
| Unknown format (e.g., `xml`) | 400 | Invalid or missing 'format' parameter |
| XLSX without POI on classpath | 400 | Excel export requires Apache POI |
| PDF without JasperReports on classpath | 400 | PDF export requires JasperReports |
| Entity has no LIST access | 405 | Method Not Allowed |

---

## Performance notes

| Format | Memory model | Notes |
|--------|--------------|-------|
| CSV | O(1) - streamed | No practical size limit |
| XLSX | O(1) - 100-row window via `SXSSFWorkbook` | POI streaming API handles large files |
| PDF | 20 pages in memory, the others in a temporary file | Layout takes time: prefer CSV or XLSX for large datasets |

- **Cursor:** Rows are read through one database cursor, 500 at a time, and forgotten once written. MySQL only does this with `useCursorFetch=true` in the JDBC URL; without it the driver loads the whole result.
- **Connection handling:** The export holds a database connection until the client has received the file. Size your connection pool for the exports you expect at the same time.
- **Timeout:** Exports follow your standard Spring MVC timeout settings. For very large exports, consider increasing `spring.mvc.async.request-timeout`.

---

## FAQ

**Q: Can I export a subset of columns?**
A: Not directly via query parameters. Use `@FlashHidden` on fields you never want exported, or create a dedicated `@FlashEntity` view that only exposes the columns you need.

**Q: Does export respect security/authorization?**
A: Yes. Export goes through the same filter chain as any other endpoint. If your entity requires authentication or specific roles, those rules apply identically to the export endpoint.

**Q: What happens with `@ManyToOne` or nested objects?**
A: Nested entities are exported as their `toString()` representation. For relational IDs, the foreign key value is used. Complex nested graphs are flattened to a single cell value.

**Q: Can I change the column header names?**
A: In PDF files, through your message files (see [Company identity and languages](#company-identity-and-languages)). CSV and XLSX exports of entities keep the Java field names; use an `ExportDataset` for other headers.

**Q: What encoding is used for CSV?**
A: UTF-8 with a BOM (byte order mark). This ensures Excel on Windows opens the file correctly without a manual import step.

**Q: Can I export to JSON instead?**
A: The standard LIST endpoint already returns JSON. Use `GET /api/{entity}?size=999999` (or a sufficiently large size) if you need all records as JSON. The export endpoint is designed for non-JSON formats.

**Q: How do I schedule recurring exports?**
A: FlashAPI does not include a scheduler. Call the export endpoint from a cron job, Spring `@Scheduled` method, or any external scheduler via HTTP.

**Q: Does the export endpoint support `Accept` header content negotiation?**
A: No. The format is determined exclusively by the `format` query parameter. The `Accept` header is ignored.

**Q: What if my JRXML template fails to compile?**
A: FlashAPI logs the compilation error and returns a 500 with a generic error message. Check your application logs for the full JasperReports stack trace. The auto-generated layout is NOT used as a fallback when a template exists but fails.

**Q: Is there a way to export all entities at once (bulk multi-entity export)?**
A: No. Each export call targets a single entity. Orchestrate multiple calls client-side if you need data from several entities.
