# Custom Services

When FlashAPI's built-in CRUD logic isn't enough, write only the part that is yours:

| What you write | What FlashAPI still does | What becomes yours |
|---|---|---|
| Hooks (`@FlashBeforeCreate`, `@FlashAfterUpdate`...) | Everything | Nothing |
| `FlashWriteOperations` service | Routes, reads, filters, exports, imports, bulk, permissions, tenant, rate limit, cache, audit, webhooks, events | The writes. Hooks, counters, soft delete and `currentUserField` too, unless you write through `FlashOperations` |
| `FlashCrudOperations` service | The same, except the reads | The writes and the reads, filters included |
| A route with `@FlashRoute` | Permissions, tenant, owner, rate limit, record limit, cache eviction, error format | The method. Write through `FlashOperations` to get the audit, webhooks, events, hooks, counters and soft delete |
| A route without it | Nothing on that route. The other generated routes stay | Everything |

## The Interface

```java
public interface FlashCrudOperations<T, ID> {
    Page<T> list(Pageable pageable, Map<String, String> filters);
    Optional<T> findById(ID id);
    T create(Map<String, Object> data);
    Optional<T> update(ID id, Map<String, Object> data);
    boolean delete(ID id);
    default boolean restore(ID id) { return false; }
}
```

All methods are required except `restore()` which has a default no-op implementation.

---

## Detection

FlashAPI detects custom services at startup in this order:

### 1. By annotation (highest priority)

```java
@Service
@FlashService(Product.class)
public class InventoryManager implements FlashCrudOperations<Product, Long> {
    // ...
}
```

### 2. By naming convention

Name your bean `{entityName}Service` (lowercase first letter):

```java
@Service
public class ProductService implements FlashCrudOperations<Product, Long> {
    // Bean name: "productService" → matches entity "Product"
}
```

### Resolution order

1. Check for beans annotated with `@FlashService(Product.class)`
2. Check for a bean named `productService` implementing `FlashWriteOperations` or `FlashCrudOperations`
3. Fall back to `GenericCrudService` (FlashAPI's built-in)

Only step 3 uses FlashAPI's built-in data access. Your service can call it through [`FlashOperations`](#flashoperations-the-generated-behaviour-in-your-code).

---

## Complete Example: OrderService

A real-world service with business rules, notifications, and constraints:

```java
@Service
public class OrderService implements FlashCrudOperations<Order, Long> {

    private final OrderRepository repo;
    private final ProductRepository productRepo;
    private final NotificationService notifications;

    public OrderService(OrderRepository repo, ProductRepository productRepo,
                        NotificationService notifications) {
        this.repo = repo;
        this.productRepo = productRepo;
        this.notifications = notifications;
    }

    @Override
    public Page<Order> list(Pageable pageable, Map<String, String> filters) {
        if (filters.containsKey("status")) {
            return repo.findByStatus(OrderStatus.valueOf(filters.get("status")), pageable);
        }
        return repo.findAll(pageable);
    }

    @Override
    public Optional<Order> findById(Long id) {
        return repo.findById(id);
    }

    @Override
    @Transactional
    public Order create(Map<String, Object> data) {
        Order order = new Order();
        order.setReference(generateReference());
        order.setStatus(OrderStatus.PENDING);
        order.setCreatedAt(Instant.now());

        Long productId = Long.valueOf(data.get("productId").toString());
        Product product = productRepo.findById(productId)
                .orElseThrow(() -> new IllegalArgumentException("Product not found: " + productId));

        if (product.getStock() <= 0) {
            throw new IllegalStateException("Product out of stock: " + product.getName());
        }

        order.setProduct(product);
        order.setQuantity(Integer.parseInt(data.get("quantity").toString()));
        order.setTotalPrice(product.getPrice().multiply(BigDecimal.valueOf(order.getQuantity())));

        product.setStock(product.getStock() - order.getQuantity());
        productRepo.save(product);

        Order saved = repo.save(order);
        notifications.sendOrderConfirmation(saved);
        return saved;
    }

    @Override
    @Transactional
    public Optional<Order> update(Long id, Map<String, Object> data) {
        return repo.findById(id).map(order -> {
            if (order.getStatus() == OrderStatus.SHIPPED) {
                throw new IllegalStateException("Cannot modify a shipped order");
            }
            if (data.containsKey("status")) {
                order.setStatus(OrderStatus.valueOf(data.get("status").toString()));
            }
            return repo.save(order);
        });
    }

    @Override
    @Transactional
    public boolean delete(Long id) {
        return repo.findById(id).map(order -> {
            if (order.getStatus() == OrderStatus.SHIPPED) {
                throw new IllegalStateException("Cannot delete a shipped order");
            }
            repo.delete(order);
            return true;
        }).orElse(false);
    }

    private String generateReference() {
        return "ORD-" + Instant.now().toEpochMilli();
    }
}
```

---

## Replacing the writes only

Most of the time only the writes carry business rules. Implement `FlashWriteOperations` and keep generated lists, filters, pagination and exports:

```java
@FlashService(Order.class)
@Transactional
public class OrderWrites implements FlashWriteOperations<Order, Long> {
    public Order create(Map<String, Object> data) { ... }
    public Optional<Order> update(Long id, Map<String, Object> data) { ... }
    public boolean delete(Long id) { ... }
}
```

FlashAPI keeps these writes inside the caller's tenant and data scope: the tenant is already in `data`, and `update` and `delete` are only called for records the caller can see. Audit entries, webhooks and events are produced for you when the entity enables them. Hooks and counters only run if you write through `FlashOperations`.

### Endpoints-only mode

```yaml
flashapi:
  endpoints-only: true
```

Entities without a service of yours become read-only, so no write ever happens without your code. Nothing else changes.

---

## `FlashOperations`: the generated behaviour in your code

Inject it in a controller, a service or a job. Each call does what the generated endpoint does: hooks, audit, counters, soft delete, webhooks, events and cache, inside the caller's tenant and data scope.

```java
@Service
public class ProductService implements FlashWriteOperations<Product, Long> {

    private final FlashOperations flash;

    public ProductService(FlashOperations flash) {
        this.flash = flash;
    }

    @Override
    public Product create(Map<String, Object> data) {
        return flash.create(Product.class, data, product -> product.setSku(generateSku()));
    }

    @Override
    public Optional<Product> update(Long id, Map<String, Object> data) {
        return Optional.of(flash.update(Product.class, id, data));
    }

    @Override
    public boolean delete(Long id) {
        flash.delete(Product.class, id);
        return true;
    }
}
```

| Method | Result |
|--------|--------|
| `list(entity, pageable, filters)` | A page, with the same filters as the URL |
| `find(entity, id)` | An `Optional` |
| `stats(entity, query)` | Counts, sums and averages, with the parameters of [`/stats`](stats.md) |
| `create(entity, data)` and `create(entity, data, adjust)` | The new record |
| `update(entity, id, data)` and `update(entity, id, data, adjust)` | The record, or `NOT_FOUND` |
| `delete(entity, id)`, `restore(entity, id)` | Nothing, or `NOT_FOUND` |

- `data` follows the rules of a request body: read-only attributes are **ignored**, passwords are hashed. Set what only the application may set in `adjust`.
- `adjust` cannot move a record to another tenant or scope. It receives the entity itself, so a password set there is not hashed.
- It checks no permission: on a route, `@FlashRoute` does.
- It never calls your `@FlashService`, so the service can use it. Your business rules do not run if a controller calls `FlashOperations` directly: call your service instead.
- Outside a request, such as in a scheduled job, it covers every tenant. Call `TenantContext.set(...)` to work in one, and `TenantContext.clear()` afterwards.

---

## `@FlashRoute`: the rules of an entity on your own route

```java
@RestController
public class OrderActions {

    private final FlashOperations flash;

    public OrderActions(FlashOperations flash) {
        this.flash = flash;
    }

    @FlashRoute(entity = Order.class, operation = CrudOperation.UPDATE)
    @PostMapping("/api/orders/{id}/ship")
    public Order ship(@PathVariable Long id) {
        return flash.update(Order.class, id, Map.of(), order -> order.setStatus(SHIPPED));
    }
}
```

Before the method runs, FlashAPI finds the tenant and data scope, checks the permission of `operation` in `@FlashSecured`, the rate limit, `maxRecords` for a `CREATE`, and the owner for an `UPDATE` or a `DELETE`. After it, the cache of the entity is cleared if the operation was a write. Errors that your own `@ExceptionHandler` methods do not handle have the [FlashAPI format](error-handling.md).

- `operation` can be one the entity does not generate: `@FlashEntity(readonly = true)` with a few routes of yours works well.
- The owner is read from the path variable `{id}`. Set `id = "orderId"` for another name, or `id = ""` if the route changes no record in particular: your method must then check the owners. A route that cannot check the owner stops the application at startup.
- An entity you return (alone, in a list or in a `Page`) is shown as the generated routes show it: without its hidden and write-only attributes. Anything else you return, a DTO for instance, is sent as it is.
- A `Callable` you return keeps the tenant. Work you start on another thread yourself (`@Async`, `CompletableFuture`) does **not**: `FlashOperations` would cover every tenant there. Read `TenantContext.get()` before, and set it in the other thread.
- Your routes are in `openapi.json`, with the FlashAPI error format, and the schema of an entity lists only the attributes it shows.

The entity needs `@FlashEntity`: that is where the rules are. To generate no route at all, exclude every operation:

```java
@FlashEntity(exclude = {"LIST", "READ", "CREATE", "UPDATE", "DELETE"}, softDelete = true, webhook = true)
```

Only `GET /{id}/history` remains, unless you set `audit = false`.

---

## Replacing other parts

Every default is declared with `@ConditionalOnMissingBean`: your own `@Bean` of the same type wins.

| Bean | Replace it to |
|------|---------------|
| `TenantResolver` | Find the tenant elsewhere (subdomain, database) |
| `ScopeResolver` | Find the allowed data scopes elsewhere |
| `PermissionResolver` | Read roles and permissions from a directory (none by default) |
| `FlashPrincipalResolver` | Identify the current user for ownership (none by default) |
| `PlanLimitResolver` | Compute `maxRecords` per plan (none by default) |
| `SecurityEvaluator` | Change how `@FlashSecured` is evaluated (extend `SpringSecurityEvaluator`) |
| `AuditService` | Store audit entries differently (extend it) |
| `FlashExceptionHandler` | Change error responses (extend it) |
| `GenericCrudService`, `SoftDeleteHandler`, `HookRegistry`, `FeatureGuardHandler` | Change the built-in behaviour (extend it) |
| `WebhookDispatcher`, `BulkHandler`, `ExportHandler`, `FlashRateLimiter`, `FlashCacheManager`, `RelationExpander`, `TenantHandler` | Build it with other arguments (these classes are final) |

```java
@Bean
TenantResolver tenants() {
    return request -> request.getServerName().split("\\.")[0];
}
```

Two beans of the same type stop the application at startup rather than being ignored.

---

## What You Control vs. What FlashAPI Handles

| Responsibility | Custom Service (you) | FlashAPI |
|----------------|---------------------|----------|
| Business logic | Yes | - |
| Data access | Yes | - |
| Validation | Yes | - |
| Transaction | - | Yes (your write and its audit entry are saved together) |
| Audit, webhooks, events | - | Yes, when the entity enables them |
| Hooks, counters, soft delete, `currentUserField` | Yes, or through `FlashOperations` | - |
| Route registration | - | Yes |
| HTTP method dispatch | - | Yes |
| Request parameter parsing | - | Yes (page, size, sort, expand) |
| Path variable conversion | - | Yes (String → Long, UUID, etc.) |
| Response serialization | - | Yes (only visible fields) |
| Error handling | - | Yes (exception → HTTP status) |
| Cache | - | Yes (read/write/invalidate) |
| Rate limiting | - | Yes (checked before delegation) |
| OpenAPI spec generation | - | Yes |

---

## Error Handling in Custom Services

What your service throws becomes a problem response (see [error-handling.md](error-handling.md) for the format):

| Exception Type | HTTP Status | `code` |
|----------------|-------------|--------|
| `IllegalArgumentException` | 400 Bad Request | `INVALID_REQUEST`, with your message |
| `FlashApiException` | Depends on the code | The `ErrorCode` you give |
| `jakarta.persistence.EntityNotFoundException` | 404 Not Found | `NOT_FOUND`, with your message |
| `org.springframework.security.access.AccessDeniedException` | 403 Forbidden | `ACCESS_DENIED` |
| Any other `RuntimeException` | 500 Internal Server Error | `INTERNAL_ERROR`, the cause is only in the log |

### Custom exceptions

Throw standard exceptions with descriptive messages:

```java
@Override
public Order create(Map<String, Object> data) {
    if (!data.containsKey("productId")) {
        throw new IllegalArgumentException("productId is required");
    }
    // ...
}
```

Response:

```json
HTTP 400 Bad Request
{"status": 400, "code": "INVALID_REQUEST", "detail": "productId is required", ...}
```

---

## Interaction with Other Features

### Cache

Cache works transparently with custom services:
- Before `list()` / `findById()` → FlashAPI checks the cache
- After `create()` / `update()` / `delete()` → FlashAPI evicts the cache
- Your service code doesn't need to know about caching, unless your own code calls it directly: write through `FlashOperations` to clear the cache then

### Rate Limiting

Rate limiting is checked **before** your service is called. If the limit is exceeded, your service never runs.

### Bulk Operations

Bulk endpoints delegate to your service:
- `POST /bulk` → calls `create()` for each item
- `PUT /bulk` → calls `update()` for each item
- `DELETE /bulk` → calls `delete()` for each item

Each item is independent - if one fails, others still succeed.

### Audit

Each write FlashAPI asks of your service is audited, with the values before and after if `trackFields = true`. Webhooks and WebSocket events follow after the commit. Nothing is recorded twice when the service writes through `FlashOperations`.

When your own code calls the service directly, FlashAPI does not see it: write through `FlashOperations` in the service to be audited in every case.

### Export

Export endpoints call your `list()` method (with no pagination limit). Your custom filters and queries apply to exports as well.

---

## Accessing EntityManager

If you need low-level JPA access:

```java
@Service
public class ProductService implements FlashCrudOperations<Product, Long> {

    private final EntityManager em;

    public ProductService(EntityManager em) {
        this.em = em;
    }

    @Override
    public Page<Product> list(Pageable pageable, Map<String, String> filters) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Product> query = cb.createQuery(Product.class);
        Root<Product> root = query.from(Product.class);
        // build custom query with criteria API
        // ...
    }
}
```

---

## Testing Custom Services

Unit test your service independently of FlashAPI:

```java
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository repo;

    @Mock
    private ProductRepository productRepo;

    @Mock
    private NotificationService notifications;

    @InjectMocks
    private OrderService service;

    @Test
    void createOrder_withValidData_succeeds() {
        Product product = new Product();
        product.setId(1L);
        product.setPrice(BigDecimal.TEN);
        product.setStock(50);

        when(productRepo.findById(1L)).thenReturn(Optional.of(product));
        when(repo.save(any())).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setId(42L);
            return o;
        });

        Map<String, Object> data = Map.of("productId", 1L, "quantity", 2);
        Order result = service.create(data);

        assertThat(result.getId()).isEqualTo(42L);
        assertThat(result.getTotalPrice()).isEqualByComparingTo("20");
        assertThat(product.getStock()).isEqualTo(48);
        verify(notifications).sendOrderConfirmation(result);
    }

    @Test
    void createOrder_outOfStock_throws() {
        Product product = new Product();
        product.setStock(0);
        when(productRepo.findById(1L)).thenReturn(Optional.of(product));

        Map<String, Object> data = Map.of("productId", 1L, "quantity", 1);

        assertThatThrownBy(() -> service.create(data))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("out of stock");
    }

    @Test
    void deleteShippedOrder_throws() {
        Order order = new Order();
        order.setStatus(OrderStatus.SHIPPED);
        when(repo.findById(1L)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.delete(1L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("shipped");
    }
}
```

Integration test via MockMvc (FlashAPI still handles routing):

```java
@SpringBootTest
@AutoConfigureMockMvc
class OrderIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void createOrder_outOfStock_returns409() throws Exception {
        // Assume product with id=1 has stock=0
        mvc.perform(post("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"productId": 1, "quantity": 1}
                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(containsString("out of stock")));
    }
}
```

---

## FAQ

**Q: What if my service name doesn't follow the convention?**

Use `@FlashService(Product.class)`:

```java
@Service
@FlashService(Product.class)
public class InventoryManager implements FlashCrudOperations<Product, Long> { }
```

**Q: Can I have one service for multiple entities?**

No. Each entity gets at most one service. If you need shared logic, extract it into a helper class that both services use.

**Q: Does my service need to be `@Transactional`?**

Not when FlashAPI calls it: each write runs in a transaction, with its audit entry. Annotate your methods if your own code calls the service too.

**Q: What happens if my service throws a checked exception?**

`FlashCrudOperations` methods don't declare checked exceptions. Wrap them in a `RuntimeException`:

```java
try {
    externalApi.call();
} catch (IOException e) {
    throw new RuntimeException("External API call failed", e);
}
```

FlashAPI returns a 500 response for unhandled runtime exceptions.

**Q: Can I inject `FlashCacheManager` into my service to control caching?**

Yes. But normally you don't need to - FlashAPI handles cache read/write/eviction around your service calls. Inject it only if you need manual eviction (e.g., after a background job updates data).

**Q: Does the `data` map in `create()` and `update()` include hidden/readOnly fields?**

No. FlashAPI filters the request body before passing it to your service. You only receive fields that are allowed for that operation (`creatableFields` for create, `updatableFields` for update).

**Q: What if I return `null` from `create()`?**

Don't. It will cause a NullPointerException during serialization. Always return the created entity.

**Q: Can I use Spring Data repositories in my custom service?**

Absolutely. This is the recommended approach:

```java
@Service
public class ProductService implements FlashCrudOperations<Product, Long> {

    private final ProductRepository repo; // Spring Data JPA repository

    public ProductService(ProductRepository repo) {
        this.repo = repo;
    }

    @Override
    public Page<Product> list(Pageable pageable, Map<String, String> filters) {
        return repo.findAll(pageable);
    }

    // ...
}
```
