# Error Handling

Every error FlashAPI sends is a problem document ([RFC 9457](https://www.rfc-editor.org/rfc/rfc9457)), served as `application/problem+json`:

```json
{
  "type": "about:blank",
  "title": "Not Found",
  "status": 404,
  "detail": "Product not found",
  "instance": "/api/products/99",
  "code": "NOT_FOUND",
  "correlationId": "8f14e45f-ceea-467f-9a36-dedd4bea2543",
  "error": "Product not found"
}
```

| Member | Use it to |
|--------|-----------|
| `code` | Decide what to do. It never changes |
| `detail` | Show something to the user. It is written in their language |
| `details` | Point at the refused fields: `[{ "field": "price", "message": "must be greater than 0" }]` |
| `correlationId` | Find the request in your logs (see [observability.md](observability.md)) |
| `error` | Same text as `detail`, kept for clients written before 4.0. Deprecated |

Some codes add a member: `limit` and `entity` (`RECORD_LIMIT_EXCEEDED`), `retryAfter` (`RATE_LIMITED`).

SQL, class names and stack traces are never sent: they go to the server log.

## Codes

| Status | Codes |
|--------|-------|
| 400 | `INVALID_REQUEST`, `MALFORMED_BODY`, `VALIDATION_FAILED`, `TENANT_REQUIRED`, `FEATURE_DISABLED` |
| 400, a value cannot be read | `INVALID_NUMBER`, `INVALID_BOOLEAN`, `INVALID_DATE`, `INVALID_TIME`, `INVALID_DATE_TIME`, `INVALID_INSTANT`, `INVALID_CHOICE`, `INVALID_VALUE` |
| 400, a parameter is wrong | `INVALID_PARAMETER`, `UNKNOWN_FILTER`, `UNSUPPORTED_FILTER`, `UNSUPPORTED_SORT`, `UNKNOWN_REFERENCE`, `LIST_EXPECTED`, `IDENTIFIER_REQUIRED`, `FORMAT_UNAVAILABLE`, `APPROVAL_INVALID` |
| 400, an imported file cannot be used | `FILE_MISSING`, `FILE_NOT_UTF8`, `FILE_UNREADABLE`, `HEADER_MISSING`, `UNKNOWN_COLUMN`, `DUPLICATE_COLUMN`, `UNNAMED_COLUMN` |
| 401 | `AUTHENTICATION_REQUIRED` |
| 403 | `ACCESS_DENIED`, `NOT_OWNER`, `OWNER_NOT_ASSIGNABLE`, `OUTSIDE_SCOPE`, `RECORD_LIMIT_EXCEEDED` |
| 404 | `NOT_FOUND` |
| 405 | `OPERATION_NOT_ALLOWED` |
| 409 | `DUPLICATE_VALUE`, `REFERENCE_CONFLICT`, `VALUE_REQUIRED`, `VALUE_TOO_LONG`, `DATA_CONFLICT`, `CONCURRENT_UPDATE`, `EXPORT_NOT_READY`, `EXPORT_FAILED`, `EXPORT_INTERRUPTED`, `IDEMPOTENCY_IN_PROGRESS` |
| 413 | `TOO_MANY_ITEMS`, `TOO_MANY_ROWS`, `BODY_TOO_LARGE` |
| 422 | `IDEMPOTENCY_CONFLICT` |
| 429 | `RATE_LIMITED`, `TOO_MANY_EXPORTS` |
| 500 | `INTERNAL_ERROR` |

A value the database refuses because it is empty or too long is a `VALIDATION_FAILED` that names the field, whether the entity has Bean Validation annotations or not. A `DUPLICATE_VALUE` names the field too when the entity has only one unique field. `VALUE_REQUIRED` and `DATA_CONFLICT` remain for what FlashAPI cannot attribute to a field of the request.

Bulk responses and import reports use the same codes, one per refused item.

## Texts and languages

The language is the one of the request (`Accept-Language`, or your `LocaleResolver`). English and French are built in; other languages get English.

When a request names no language, Spring uses the one of the server. Set `spring.web.locale=en` to choose it yourself.

To change a text or add a language, use the name of the code in your own message files:

```properties
# src/main/resources/messages_es.properties
flashapi.error.NOT_FOUND={0} no encontrado
flashapi.error.AUTHENTICATION_REQUIRED=Inicie sesión
```

The arguments are the ones of the built-in text, in `flashapi/errors.properties` inside the library. Spring Boot reads your files only if a `messages.properties` exists, even an empty one.

## Validation

Annotate the entity, the refused fields are named:

```java
@NotNull
@Min(0)
private BigDecimal price;
```

```json
{
  "status": 400,
  "code": "VALIDATION_FAILED",
  "detail": "Validation failed",
  "details": [
    { "field": "price", "message": "must be greater than or equal to 0" }
  ]
}
```

## Errors from your own code

What your hooks and services throw is translated too:

| You throw | Client receives |
|-----------|-----------------|
| `IllegalArgumentException` | 400 `INVALID_REQUEST`, with your message |
| `SecurityException` | 403 `ACCESS_DENIED`, with your message |
| `EntityNotFoundException` | 404 `NOT_FOUND`, with your message |
| `new FlashApiException(ErrorCode.…, args)` | The code you chose, with its text |
| Anything else | 500 `INTERNAL_ERROR`, the cause is in the log |

An error cancels the transaction: nothing is half written.

For your own exceptions and codes, register a `@RestControllerAdvice` that runs before FlashAPI's:

```java
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class StockErrors {

    @ExceptionHandler(OutOfStockException.class)
    ProblemDetail outOfStock(OutOfStockException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("code", "OUT_OF_STOCK");
        return problem;
    }
}
```
