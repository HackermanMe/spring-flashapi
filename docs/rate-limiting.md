# Rate Limiting

FlashAPI includes built-in per-IP rate limiting counted in memory. No additional dependencies required.

## Quick Start

```java
@Entity
@FlashEntity(rateLimit = true, rateLimitRequests = 100, rateLimitWindow = 60)
public class Product {
    // 100 requests per 60 seconds per client IP
}
```

All endpoints for this entity (`GET /api/products`, `GET /api/products/{id}`, `POST`, `PUT`, `DELETE`, bulk, export) share the same limit.

## How It Works

- The first request of a client opens a window of `rateLimitWindow` seconds for this entity.
- The requests of the window are counted. Above `rateLimitRequests`, they receive HTTP `429 Too Many Requests`.
- When the window ends, the count starts again from zero.

## Response Headers

Rate limit headers are included on **every response** when rate limiting is enabled for the entity:

```http
X-RateLimit-Limit: 100
X-RateLimit-Remaining: 97
X-RateLimit-Reset: 60
```

| Header | Description |
|--------|-------------|
| `X-RateLimit-Limit` | Maximum requests allowed per window |
| `X-RateLimit-Remaining` | Remaining requests in the current window |
| `X-RateLimit-Reset` | Seconds until the window resets |

## When the Limit is Exceeded

```http
HTTP/1.1 429 Too Many Requests
Retry-After: 60
X-RateLimit-Limit: 100
X-RateLimit-Remaining: 0
X-RateLimit-Reset: 60
Content-Type: application/problem+json

{
  "status": 429,
  "code": "RATE_LIMITED",
  "detail": "Rate limit exceeded",
  "retryAfter": 60
}
```

`Retry-After` is the number of seconds left before the window ends.

## Annotation Reference

| Attribute | Type | Default | Description |
|-----------|------|---------|-------------|
| `rateLimit` | `boolean` | `false` | Enable rate limiting for this entity |
| `rateLimitRequests` | `int` | `100` | Max requests per window per client IP |
| `rateLimitWindow` | `int` | `60` | Window duration in seconds |

## Per-Entity Configuration

Different entities can have different limits:

```java
@FlashEntity(rateLimit = true, rateLimitRequests = 1000, rateLimitWindow = 60)
public class Product { }  // High-traffic: 1000 req/min

@FlashEntity(rateLimit = true, rateLimitRequests = 10, rateLimitWindow = 60)
public class Order { }    // Sensitive: 10 req/min

@FlashEntity(rateLimit = true, rateLimitRequests = 5, rateLimitWindow = 3600)
public class PasswordReset { }  // Very strict: 5 req/hour
```

## IP Resolution

The client is identified by `HttpServletRequest.getRemoteAddr()`. `X-Forwarded-For` is not read directly, because any client can forge it.

Behind a reverse proxy (Nginx, AWS ALB, Cloudflare, Traefik), see [Load Balancers](#rate-limiting-and-load-balancers).

## Concrete curl Example

```bash
# Entity configured with rateLimitRequests = 3, rateLimitWindow = 60

# Requests 1-3: succeed
curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/api/products
# 200

curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/api/products
# 200

curl -s -o /dev/null -w "%{http_code}" http://localhost:8080/api/products
# 200

# Request 4: rate limited
curl -s -w "\nHTTP %{http_code}\n" http://localhost:8080/api/products
# {"status":429,"code":"RATE_LIMITED","detail":"Rate limit exceeded","retryAfter":60}
# HTTP 429

# With verbose headers:
curl -v http://localhost:8080/api/products 2>&1 | grep -E "< HTTP|Retry-After"
# < HTTP/1.1 429
# < Retry-After: 60
```

## Limiting by User Instead of Address

Extend `FlashRateLimiter` and say who a request is counted for. Returning null means no limit:

```java
@Component
public class UserRateLimiter extends FlashRateLimiter {

    public UserRateLimiter(RateLimitStore store) {
        super(store); // or super(), to count in memory
    }

    @Override
    protected String clientOf(HttpServletRequest request) {
        if (request.isUserInRole("PARTNER")) return null;
        Principal user = request.getUserPrincipal();
        return user != null ? user.getName() : super.clientOf(request);
    }
}
```

## Several Instances

By default each instance counts on its own, so N instances allow N times the limit. Count in Redis or in the database instead:

```properties
flashapi.rate-limit.store=redis
# or
flashapi.rate-limit.store=jdbc
```

See [scaling.md](scaling.md). When the store does not answer, requests are let through and a warning is logged.

## Testing Rate Limits

### Integration test with MockMvc

```java
@SpringBootTest
@AutoConfigureMockMvc
class RateLimitTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void shouldReturn429WhenRateLimitExceeded() throws Exception {
        // Entity configured with rateLimitRequests = 3
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(get("/api/products"))
                   .andExpect(status().isOk())
                   .andExpect(header().exists("X-RateLimit-Limit"))
                   .andExpect(header().exists("X-RateLimit-Remaining"))
                   .andExpect(header().exists("X-RateLimit-Reset"));
        }

        // 4th request exceeds the limit
        mockMvc.perform(get("/api/products"))
               .andExpect(status().isTooManyRequests())
               .andExpect(jsonPath("$.error").value("Rate limit exceeded"))
               .andExpect(jsonPath("$.status").value(429))
               .andExpect(header().exists("Retry-After"))
               .andExpect(header().string("X-RateLimit-Remaining", "0"));
    }
}
```

### Testing with different IPs

```java
mockMvc.perform(get("/api/products").with(request -> {
    request.setRemoteAddr("10.0.0.1");
    return request;
}));
```

Counts are kept between the tests of a same context. Use a different address in each test, or `@DirtiesContext`.

## Rate Limiting and Load Balancers

### Behind a reverse proxy

Without configuration, every request appears to come from the proxy and all clients share one limit. Let Spring Boot read the forwarded headers:

```properties
server.forward-headers-strategy=native
```

Tomcat then only accepts them from trusted (private network) proxies, adjustable with `server.tomcat.remoteip.internal-proxies`. Make sure the proxy sets the header itself:

```nginx
proxy_set_header X-Forwarded-For $remote_addr;
```
## FAQ

**Q: Does rate limiting apply to bulk endpoints?**
A: Yes. A single bulk request counts as one request. If you bulk-create 100 items, that counts as 1 request against the limit.

**Q: Can I rate-limit by user ID instead of IP?**
A: Yes, see [Limiting by User Instead of Address](#limiting-by-user-instead-of-address).

**Q: Does the rate limiter count failed requests (404, 500)?**
A: Yes. Requests are counted before they are executed, whatever the result.

**Q: Can I set global rate limits instead of per-entity?**
A: FlashAPI rate limiting is per-entity. For a global limit, use a servlet filter or Spring Cloud Gateway's built-in rate limiter upstream.

**Q: Is there a way to whitelist certain IPs?**
A: Yes: return null for them in `clientOf`.
