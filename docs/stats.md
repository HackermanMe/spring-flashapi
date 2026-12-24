# Figures (Counts, Sums, Averages)

Every `@FlashEntity` with LIST access answers how many records match and what their numbers add up to, for a dashboard or a report. The groups are made by the database: no record is loaded.

## Endpoint

```
GET /api/orders/stats?groupBy=status&metrics=sum:total,avg:total
```

```json
{
  "data": [
    { "group": "PAID", "count": 12, "sum": { "total": 340.5 }, "avg": { "total": 28.375 } },
    { "group": "LATE", "count": 3, "sum": { "total": 90 }, "avg": { "total": 30 } }
  ],
  "meta": { "total": 15, "truncated": false }
}
```

| Parameter | Value |
|-----------|-------|
| `groupBy` | An attribute, or the key of a relation (`categoryId`). A date is cut with `:day` (the default), `:month` or `:year`: `groupBy=createdAt:month` gives `"2026-12"`. Without it, one row covers everything and has no `group` |
| `metrics` | `sum:`, `avg:`, `min:` or `max:` and a number of the entity, separated by commas. `count` is always given |
| `sort` | `count`, `group` or one of the metrics, then `,asc` or `,desc` |
| `size` | The most groups to give: 100 by default, 1000 at most. `meta.truncated` says that there are more |

The filters, the `search` and `deleted=true` of the list apply: `GET /api/orders/stats?createdAt.gte=2026-01-01T00:00:00Z&metrics=sum:total`.

Without `sort`, the largest groups come first. Dates come in the order of time, and when there are more than `size`, the most recent ones are kept.

A `sum`, `avg`, `min` or `max` of nothing is `null`. Records without a value for the group make a group of their own, `null`, which comes last. Periods without any record are not in the answer.

## Rules

- Whoever may list may ask. The tenant, the data scope, the owner and soft delete limit the figures exactly like the list.
- Hidden and write-only attributes are refused, like any name that is not a visible attribute of the right type (`INVALID_PARAMETER`, with the ones that work).
- The route is not there when your application reads the records itself (`FlashCrudOperations`, or your own controller on `GET /api/orders`): FlashAPI does not know your rules, and the figures could tell more than they allow. Your own route at `/api/orders/stats` always wins.
- Answers are cached with `@FlashEntity(cache = true)`, and dropped at the next write.
- Dates with a time zone (`Instant`, `OffsetDateTime`) are cut in the time zone of the database session. Run the application in UTC, or set `spring.jpa.properties.hibernate.jdbc.time_zone`, if that matters to you.

## In your code

```java
Map<String, Object> figures = flash.stats(Order.class, Map.of("groupBy", "status", "metrics", "sum:total"));
```

AI agents have the same thing as the tool `stats_orders`, so that they do not read every page to count ([mcp.md](mcp.md)).
