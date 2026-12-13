package io.github.hackermanme.flashapi.cache;

import io.github.hackermanme.flashapi.registry.EntityMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

import java.util.ArrayList;
import java.util.List;

public final class FlashCacheManager {

    private static final Logger log = LoggerFactory.getLogger(FlashCacheManager.class);
    private static final String CACHE_PREFIX = "flashapi:";

    private final CacheManager cacheManager;

    public FlashCacheManager(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    public Object getFromCache(EntityMetadata meta, String key) {
        if (!meta.cacheEnabled() || cacheManager == null) return null;
        try {
            Cache cache = cacheManager.getCache(cacheName(meta));
            if (cache == null) return null;
            Cache.ValueWrapper wrapper = cache.get(key);
            // entries are [expiresAtMillis, value]: Spring's Cache abstraction has no per-entry TTL
            if (wrapper == null || !(wrapper.get() instanceof List<?> entry)) return null;
            if (((Number) entry.get(0)).longValue() < System.currentTimeMillis()) {
                cache.evictIfPresent(key);
                return null;
            }
            return entry.get(1);
        } catch (Exception e) {
            log.warn("FlashAPI: cache read failed for {}, bypassing: {}", meta.entityName(), e.getMessage());
            return null;
        }
    }

    public void putInCache(EntityMetadata meta, String key, Object value) {
        if (!meta.cacheEnabled() || cacheManager == null) return;
        try {
            Cache cache = cacheManager.getCache(cacheName(meta));
            if (cache != null) {
                long expiresAt = meta.cacheTtl() > 0
                        ? System.currentTimeMillis() + meta.cacheTtl() * 1000L : Long.MAX_VALUE;
                cache.put(key, new ArrayList<>(List.of(expiresAt, value)));
            }
        } catch (Exception e) {
            log.warn("FlashAPI: cache write failed for {}, bypassing: {}", meta.entityName(), e.getMessage());
        }
    }

    public void evict(EntityMetadata meta) {
        if (!meta.cacheEnabled() || cacheManager == null) return;
        try {
            Cache cache = cacheManager.getCache(cacheName(meta));
            if (cache != null) {
                cache.invalidate(); // clear() may be deferred: the next read would still see the old entry
                log.debug("FlashAPI: cache evicted for {}", meta.entityName());
            }
        } catch (Exception e) {
            log.warn("FlashAPI: cache eviction failed for {}, bypassing: {}", meta.entityName(), e.getMessage());
        }
    }

    public void evictEntry(EntityMetadata meta, String key) {
        if (!meta.cacheEnabled() || cacheManager == null) return;
        try {
            Cache cache = cacheManager.getCache(cacheName(meta));
            if (cache != null) {
                cache.evictIfPresent(key);
            }
        } catch (Exception e) {
            log.warn("FlashAPI: cache eviction failed for {}/{}, bypassing: {}", meta.entityName(), key, e.getMessage());
        }
    }

    public boolean isAvailable() {
        return cacheManager != null;
    }

    private String cacheName(EntityMetadata meta) {
        return CACHE_PREFIX + meta.path();
    }
}
