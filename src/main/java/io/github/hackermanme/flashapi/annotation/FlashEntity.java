package io.github.hackermanme.flashapi.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a JPA entity for automatic CRUD endpoint generation.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface FlashEntity {

    /**
     * URL path for this entity. Defaults to pluralized lowercase class name.
     * Example: "products" → generates /api/products
     */
    String path() default "";

    /**
     * HTTP methods to exclude from generation.
     * Values: "CREATE", "READ", "UPDATE", "DELETE", "LIST"
     */
    String[] exclude() default {};

    /**
     * If set, ONLY these methods are generated. Mutually exclusive with exclude().
     */
    String[] only() default {};

    /**
     * Shortcut for only={"LIST","READ"}. Mutually exclusive with only() and exclude().
     */
    boolean readonly() default false;

    /**
     * Enable soft delete. DELETE marks the entity instead of removing it.
     */
    boolean softDelete() default false;

    /**
     * Enable response caching for GET endpoints.
     */
    boolean cache() default false;

    /**
     * Cache TTL in seconds. Only used if cache=true.
     */
    int cacheTtl() default 300;

    /**
     * Field used as the URL path variable for single-resource endpoints.
     * Defaults to the @Id field. Use this to expose a UUID or slug instead of the primary key.
     * The field must exist on the entity and have a unique constraint.
     * Example: lookupField = "trackingId" → GET /api/eleves/{trackingId}
     */
    String lookupField() default "";

    /**
     * Field name to auto-inject the authenticated user's identity on CREATE.
     * Supports scalar fields (String, Long, UUID) and @ManyToOne relations.
     * The field is stripped from the request body (client cannot override)
     * and treated as read-only on UPDATE.
     */
    String currentUserField() default "";

    /**
     * Enable rate limiting for this entity's endpoints.
     */
    boolean rateLimit() default false;

    /**
     * Maximum requests per window per client IP. Only used if rateLimit=true.
     */
    int rateLimitRequests() default 100;

    /**
     * Rate limit window in seconds. Only used if rateLimit=true.
     */
    int rateLimitWindow() default 60;

    /** Enable audit logging for this entity. */
    boolean audit() default true;

    /** Log individual field changes (old → new). Only used if audit=true. */
    boolean trackFields() default false;

    /** Field name for multi-tenant isolation. Empty = disabled. */
    String tenantField() default "";

    /**
     * Field partitioning records below the tenant (branch, site, region...). Users only see
     * and write the values allowed by the {@code ScopeResolver}. Empty = disabled.
     */
    String scopeField() default "";

    /** Enable webhook notifications on write operations. */
    boolean webhook() default false;

    /** Webhook events to fire. Only used if webhook=true. */
    String[] webhookEvents() default {"CREATE", "UPDATE", "DELETE"};

    /** Generate the export endpoint. */
    boolean export() default true;

    /** Generate the bulk endpoints. */
    boolean bulk() default true;

    /** Let users who can create records import them from CSV and XLSX files. */
    boolean importable() default false;

    /** Send WebSocket events when records change. */
    boolean websocket() default true;

    /**
     * What AI agents may do with this entity, once {@code flashapi.mcp.enabled=true}: among the allowed
     * operations, and always with the rights of the user they work for. {@code {}} hides the entity from them.
     */
    String[] mcp() default {"LIST", "READ", "CREATE", "UPDATE", "DELETE"};

    /** Maximum records allowed (0 = unlimited). */
    long maxRecords() default 0;
}
