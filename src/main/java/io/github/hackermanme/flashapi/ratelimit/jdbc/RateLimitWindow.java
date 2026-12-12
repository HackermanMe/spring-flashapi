package io.github.hackermanme.flashapi.ratelimit.jdbc;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

@Entity
@Table(name = "flash_rate_limits", indexes = @Index(name = "idx_rate_limit_ends_at", columnList = "ends_at"))
public class RateLimitWindow {

    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false)
    private long hits;

    /** Milliseconds since the epoch. */
    @Column(name = "ends_at", nullable = false)
    private long endsAt;

    protected RateLimitWindow() {}

    RateLimitWindow(String id, long hits, long endsAt) {
        this.id = id;
        this.hits = hits;
        this.endsAt = endsAt;
    }

    long hits() { return hits; }
    long endsAt() { return endsAt; }
}
