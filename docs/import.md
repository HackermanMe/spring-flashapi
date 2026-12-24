# Import

Create records from a CSV or XLSX file. Off by default, turned on per entity:

```java
@Entity
@FlashEntity(importable = true)
@FlashSecured(read = "authenticated", create = "ADMIN")
public class Product { ... }
```

| Request | What it does |
|---------|--------------|
| `GET /api/products/import/template?format=csv` | An empty file with the expected columns (`csv` or `xlsx`) |
| `POST /api/products/import` | Imports the file sent as `multipart/form-data`, in a part named `file` |

```bash
curl -F file=@products.csv "https://example.com/api/products/import?dryRun=true"
```

| Parameter | Values | Default | |
|-----------|--------|---------|---|
| `dryRun` | `true`, `false` | `false` | Check every row, write nothing |
| `mode` | `all`, `partial` | `all` | `all`: one row in error refuses the whole file. `partial`: the valid rows are kept |
| `report` | `json`, `csv` | `json` | `csv` returns the errors as a file, ready for a spreadsheet |

Importing needs the right to create, and each row goes through the normal create path: validation, hooks, tenant, owner, audit, webhooks.

## The report

```json
{
  "dryRun": false,
  "total": 3,
  "imported": 0,
  "errors": [
    { "row": 3, "column": "price", "code": "INVALID_NUMBER", "message": "Expected a number like 1234.5" },
    { "row": 4, "column": "sku", "code": "DUPLICATE_VALUE", "message": "Duplicate value violates unique constraint" }
  ]
}
```

`row` is the number a spreadsheet shows: the header is row 1. Values that cannot be read are checked first; a row with such an error is not checked further.

| Status | When |
|--------|------|
| 200 | Imported, or dry run finished (it may list errors) |
| 400 | The file cannot be used: unknown or repeated column, wrong format, not UTF-8 |
| 413 | More rows than `flashapi.import.max-rows`, or a file above the multipart limit |
| 422 | `mode=all` and at least one row in error: nothing was written |

## The file

- The first row holds the field names, in any order. Leave out the columns you do not need. An unknown column is an error, not a silent loss.
- An empty cell means `null`. To keep the default value of a field, remove its column.
- Dates are ISO (`2026-03-31`, `2026-03-31T08:15:00`) or real date cells in XLSX. Booleans are `true` and `false`, or `1` and `0`.
- A many-to-one relation is given by its id, in a column named `teamId` for a field `team`.
- CSV must be UTF-8. The separator is a comma, a semicolon or a tab, detected from the header.
- Read-only, generated, tenant, owner and soft-delete fields cannot be imported.

An import only creates records. Importing the same file twice creates them twice, unless a unique constraint refuses them.

To get a file that can be imported back, ask for the same columns: `GET /api/products/export?format=xlsx&reimportable=true`.

## Your own import

For updates, several entities per row or another system, declare a bean:

```java
@Component
class PriceImport implements ImportDataset {

    public String id() { return "prices"; }              // POST /api/imports/prices
    public String permission() { return "ADMIN"; }

    public List<ImportColumn> columns() {
        return List.of(new ImportColumn("code", String.class), new ImportColumn("price", BigDecimal.class));
    }

    public void importRow(Map<String, Object> row) {
        if (products.updatePrice((String) row.get("code"), (BigDecimal) row.get("price")) == 0) {
            throw new IllegalArgumentException("Unknown product " + row.get("code"));
        }
    }
}
```

The message of an `IllegalArgumentException` is shown to the user. Any other unexpected failure is logged and reported as `INTERNAL_ERROR`.

## Good to know

- **A dry run really runs the rows, then rolls back.** Hooks and custom services are called. FlashAPI's own webhooks, WebSocket messages and events wait for the commit, so none is sent; an e-mail or an HTTP call made directly by your hook cannot be undone. Send those from an `@TransactionalEventListener`.
- `mode=all` uses one transaction for the whole file, `mode=partial` one per row.
- Spring Boot refuses uploads above 1 MB by default: raise `spring.servlet.multipart.max-file-size` and `max-request-size`.
- A `FlashDataImportedEvent` (who, what, how many rows) is published after each real import.

```yaml
flashapi:
  import:
    enabled: true      # false removes every import endpoint
    max-rows: 10000
```
