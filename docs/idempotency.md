# Idempotency Keys

A double click or a network retry can send the same request twice. With an idempotency key, the second one gets the answer of the first, and nothing is written again.

## Turn It On

```yaml
flashapi:
  idempotency:
    enabled: true
    store: jpa                  # or redis, see scaling
    ttl-hours: 24
    cleanup-interval-hours: 6
    max-body-size: 1048576      # bytes. Above it, a request with a key is refused (413)
```

See [Running Several Instances](scaling.md) for Redis.

## Use It

```javascript
await fetch('/api/invoices', {
  method: 'POST',
  headers: {
    'Idempotency-Key': crypto.randomUUID(),
    'Content-Type': 'application/json'
  },
  body: JSON.stringify({ amount: 150 })
});
```

The repeated request answers:

```http
HTTP/1.1 201 Created
Idempotency-Replay: true

{"data": {"id": 123, "amount": 150}}
```

It works for `POST`, `PUT`, `PATCH` and `DELETE`. A request without the header is processed as usual.

## Rules

| Situation | Answer |
|---|---|
| Same key, same request | The stored answer |
| Same key, other path, method or body | 422 `IDEMPOTENCY_CONFLICT` |
| Same key, first request still running | 409 `IDEMPOTENCY_IN_PROGRESS` |

- A key belongs to the user and the tenant that sent it: another user never receives your answer. Visitors who are not signed in share the same space, so use keys nobody can guess (UUID v4).
- Only `2xx` answers are stored. A request that fails frees its key.
- Of the request, only a hash of the body is kept. The answer is kept as it was sent, until the key expires. Hidden and write-only fields are never in it.
- `multipart` and `form-urlencoded` requests are not covered.
- `@Version` answers another question: two people who change the same record at the same time.
