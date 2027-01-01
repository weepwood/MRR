package com.weepwood.imgapi.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.CacheManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Local scan lookup invalidation for writes that may alter archive identity. */
public final class ScanQueryCacheInvalidation {
    private static final Logger LOG = LoggerFactory.getLogger(ScanQueryCacheInvalidation.class);

    private ScanQueryCacheInvalidation() {}

    public static void afterCommit(CacheManager caches) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // Synchronizations belong to the current transaction; REQUIRES_NEW
            // suspends the outer list. Do not use a process-wide pending flag.
            boolean scheduled = TransactionSynchronizationManager.getSynchronizations().stream()
                    .anyMatch(s -> s instanceof Invalidation invalidation && invalidation.caches == caches);
            if (!scheduled) TransactionSynchronizationManager.registerSynchronization(new Invalidation(caches));
        } else {
            invalidate(caches);
        }
    }

    private static final class Invalidation implements TransactionSynchronization {
        private final CacheManager caches;
        private Invalidation(CacheManager caches) { this.caches = caches; }
        @Override public void afterCommit() { invalidate(caches); }
    }

    private static void invalidate(CacheManager caches) {
        for (String name : CacheConfig.SCAN_QUERY_CACHES) {
            try {
                var cache = caches.getCache(name);
                if (cache != null) cache.clear();
            } catch (RuntimeException failure) {
                // A committed write cannot be undone here. Continue evicting other
                // caches; report only the fixed cache name and exception type.
                LOG.error("Scan query cache invalidation failed: cache={}, errorType={}",
                        name, failure.getClass().getSimpleName());
            }
        }
    }
}
