package io.github.hackermanme.flashapi.idempotency;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "flashapi.idempotency")
public class IdempotencyProperties {

    public enum Store { JPA, REDIS }

    /** Where keys are kept. Both are shared by every instance. */
    private Store store = Store.JPA;

    private boolean enabled = false;
    private int ttlHours = 24;
    private int cleanupIntervalHours = 6;
    /** Larger request bodies sent with an Idempotency-Key are refused (413). */
    private int maxBodySize = 1048576;

    public Store getStore() {
        return store;
    }

    public void setStore(Store store) {
        this.store = store;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getTtlHours() {
        return ttlHours;
    }

    public void setTtlHours(int ttlHours) {
        this.ttlHours = ttlHours;
    }

    public int getCleanupIntervalHours() {
        return cleanupIntervalHours;
    }

    public void setCleanupIntervalHours(int cleanupIntervalHours) {
        this.cleanupIntervalHours = cleanupIntervalHours;
    }

    public int getMaxBodySize() {
        return maxBodySize;
    }

    public void setMaxBodySize(int maxBodySize) {
        this.maxBodySize = maxBodySize;
    }
}
