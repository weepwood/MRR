package com.weepwood.imgapi.config;

import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;

import java.util.function.Predicate;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.springframework.cache.Cache.ValueRetrievalException;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.entity.Scan;
import java.util.Date;
import org.springframework.cache.support.NoOpCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Preserves the configured Caffeine cache and its keys while fencing stale
 * puts from Spring Cacheable lookups across invalidation.
 * The database call never holds this monitor.
 */
public final class GenerationAwareScanCache extends CaffeineCache {
    private static final Logger LOG = LoggerFactory.getLogger(GenerationAwareScanCache.class);
    private long generation;
    private volatile boolean bypassed;
    private volatile long invalidationFailures;
    private static final int MAX_CACHED_ROWS = 10_000;
    private static final int MAX_PENDING = 1000;
    private record LoadKey(long generation, Object key) {}
    private final Map<LoadKey, CompletableFuture<Object>> pending = new HashMap<>();

    public GenerationAwareScanCache(String name, com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache) {
        super(name, nativeCache);
    }

    /** Each Cacheable invocation gets a view of the same native cache. */
    public synchronized Cache lookupView() {
        long observedGeneration = generation;
        return new CaffeineCache(getName(), getNativeCache()) {
            @Override
            public <T> T get(Object key, Callable<T> loader) {
                return load(key, loader);
            }

            @Override
            protected Object lookup(Object key) {
                return GenerationAwareScanCache.this.lookup(key);
            }

            @Override
            protected Object fromStoreValue(Object value) {
                return GenerationAwareScanCache.this.fromStoreValue(value);
            }

            @Override
            public void put(Object key, Object value) {
                GenerationAwareScanCache.this.put(key, value, observedGeneration);
            }

            @Override
            public ValueWrapper putIfAbsent(Object key, Object value) {
                return GenerationAwareScanCache.this.putIfAbsent(key, value, observedGeneration);
            }
        };
    }

    @SuppressWarnings("unchecked")
    private <T> T load(Object key, Callable<T> loader) {
        Object cached = null;
        LoadKey loadKey = null;
        CompletableFuture<Object> flight = null;
        boolean leader = false;
        synchronized (this) {
            if (!bypassed) {
                cached = getNativeCache().getIfPresent(key);
                if (cached == null) {
                    loadKey = new LoadKey(generation, key);
                    flight = pending.get(loadKey);
                    leader = flight == null;
                    if (leader && pending.size() < MAX_PENDING) {
                        flight = new CompletableFuture<>();
                        pending.put(loadKey, flight);
                    }
                }
            }
        }
        // Stored values stay private. Copying a retained snapshot need not block other keys.
        if (cached != null) return (T) fromStoreValue(cached);
        if (loadKey == null) return new NoOpCache(getName()).get(key, loader);
        if (!leader) {
            try {
                return (T) snapshot(flight.get());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ValueRetrievalException(key, loader, interrupted);
            } catch (ExecutionException failure) {
                throw new ValueRetrievalException(key, loader, failure.getCause());
            }
        }
        // Above the bounded registry, preserve normal query semantics without tracking new keys.
        try {
            T value = loader.call();
            boolean store = cacheable(value);
            // The cache and the flight can share this private snapshot. Every caller gets
            // its own copy or the leader's original mapper result.
            Object shared = store || flight != null ? snapshot(value) : null;
            Object stored = store ? super.toStoreValue(indexed(shared)) : null;
            synchronized (this) {
                if (store && acceptsWrite(loadKey.generation())) {
                    getNativeCache().put(key, stored);
                }
                if (flight != null) {
                    flight.complete(shared);
                    pending.remove(loadKey, flight);
                }
            }
            return value;
        } catch (Throwable failure) {
            synchronized (this) {
                if (flight != null) {
                    flight.completeExceptionally(failure);
                    pending.remove(loadKey, flight);
                }
            }
            throw new ValueRetrievalException(key, loader, failure);
        }
    }

    @Override
    protected synchronized Object lookup(Object key) {
        return bypassed ? null : super.lookup(key);
    }

    @Override
    public <T> T get(Object key, Callable<T> loader) {
        return load(key, loader);
    }

    @Override
    protected Object toStoreValue(Object value) {
        return super.toStoreValue(indexed(snapshot(value)));
    }

    @Override
    protected Object fromStoreValue(Object value) {
        return snapshot(unwrap(super.fromStoreValue(value)));
    }

    @Override
    public void put(Object key, Object value) {
        put(key, value, currentGeneration());
    }

    private void put(Object key, Object value, long expectedGeneration) {
        if (!acceptsWrite(expectedGeneration)) return;
        if (oversized(value)) {
            synchronized (this) {
                if (acceptsWrite(expectedGeneration)) evict(key);
            }
            return;
        }
        Object stored = toStoreValue(value);
        synchronized (this) {
            if (acceptsWrite(expectedGeneration)) getNativeCache().put(key, stored);
        }
    }

    @Override
    public ValueWrapper putIfAbsent(Object key, Object value) {
        return putIfAbsent(key, value, currentGeneration());
    }

    private ValueWrapper putIfAbsent(Object key, Object value, long expectedGeneration) {
        if (!acceptsWrite(expectedGeneration)) return null;
        Object stored = oversized(value) ? null : toStoreValue(value);
        Object existing;
        synchronized (this) {
            if (!acceptsWrite(expectedGeneration)) return null;
            existing = stored == null ? getNativeCache().getIfPresent(key)
                    : getNativeCache().asMap().putIfAbsent(key, stored);
        }
        return toValueWrapper(existing);
    }

    private synchronized long currentGeneration() {
        return generation;
    }

    private synchronized boolean acceptsWrite(long expectedGeneration) {
        return !bypassed && generation == expectedGeneration;
    }

    private static Object snapshot(Object value) {
        if (value instanceof Scan scan) return copyScan(scan);
        if (value instanceof ArchiveLookupResult lookup) {
            return new ArchiveLookupResult(lookup.scans().stream().map(GenerationAwareScanCache::copyScan).toList(),
                    lookup.strategy(), lookup.fallbackReason(), lookup.archiveId());
        }
        if (value instanceof List<?> list) return list.stream().map(GenerationAwareScanCache::snapshot).toList();
        return value;
    }

    private static Scan copyScan(Scan scan) {
        var copy = new Scan(scan.getId(), scan.getBrxh(), scan.getBah(), scan.getSjh(), scan.getFilename(),
                scan.getBtype(), scan.getPages(), scan.getOpenerNo(), copyDate(scan.getUploadDate()),
                scan.getUploadFlag(), scan.getFolder());
        copy.setArchiveId(scan.getArchiveId());
        copy.setSourceType(scan.getSourceType());
        copy.setSourceNode(scan.getSourceNode());
        copy.setSourceRef(scan.getSourceRef());
        copy.setOssUrl(scan.getOssUrl());
        copy.setFileSize(scan.getFileSize());
        copy.setChecksumMd5(scan.getChecksumMd5());
        copy.setMigrationStatus(scan.getMigrationStatus());
        copy.setMigrationAttempts(scan.getMigrationAttempts());
        copy.setMigrationErrorCode(scan.getMigrationErrorCode());
        copy.setMigrationNextRetryAt(copyDate(scan.getMigrationNextRetryAt()));
        copy.setMigrationUpdatedAt(copyDate(scan.getMigrationUpdatedAt()));
        copy.setMigratedAt(copyDate(scan.getMigratedAt()));
        return copy;
    }

    private static Date copyDate(Date date) {
        return date == null ? null : (Date) date.clone();
    }

    /** Local operational state; contains no cache keys or medical data. */
    public boolean isBypassed() {
        return bypassed;
    }

    public long invalidationFailures() {
        return invalidationFailures;
    }

    private void failInvalidation(RuntimeException failure) {
        invalidationFailures++;
        bypassed = true;
        LOG.error("Scan cache bypassed after invalidation failure: cache={}, errorType={}",
                getName(), failure.getClass().getSimpleName());
    }

    private void recovered() {
        if (bypassed) LOG.info("Scan cache recovered after full invalidation: cache={}", getName());
        bypassed = false;
    }

    // Keep the index with its snapshot. Eviction, replacement and expiry release both together.
    private record Indexed(Object snapshot, java.util.Set<Integer> scans, java.util.Set<Long> archives) {}

    private static Object indexed(Object value) {
        if (rowCount(value) < 64) return value;
        var ids = new java.util.HashSet<Integer>();
        var archives = new java.util.HashSet<Long>();
        List<?> scans;
        if (value instanceof ArchiveLookupResult lookup) {
            if (lookup.archiveId() != null) archives.add(lookup.archiveId());
            scans = lookup.scans();
        } else if (value instanceof List<?> rows) {
            scans = rows;
        } else return value;
        for (Object item : scans) {
            if (item instanceof Scan scan) {
                if (scan.getId() != null) ids.add(scan.getId());
                if (scan.getArchiveId() != null) archives.add(scan.getArchiveId());
            }
        }
        return new Indexed(value, ids, archives);
    }

    private static Object unwrap(Object value) {
        return value instanceof Indexed indexed ? indexed.snapshot() : value;
    }

    static int rowCount(Object stored) {
        Object value = unwrap(stored);
        if (value instanceof ArchiveLookupResult lookup) return lookup.resultCount();
        return value instanceof List<?> list ? list.size() : 1;
    }

    private boolean oversized(Object value) {
        return rowCount(value) > MAX_CACHED_ROWS;
    }

    private boolean cacheable(Object value) {
        return value != null && !oversized(value)
                && (!(value instanceof List<?> list) || !list.isEmpty())
                && (!(value instanceof ArchiveLookupResult lookup) || lookup.resultCount() != 0);
    }

    /** Fence all pending puts, but remove only already cached matching results. */
    public void invalidateMatching(Predicate<Object> affected) {
        invalidateStored(value -> affected.test(unwrap(value)));
    }

    public void invalidateScan(Integer scanId, Long archiveId) {
        invalidateStored(value -> {
            if (value instanceof Indexed indexed) {
                return indexed.scans().contains(scanId) || indexed.archives().contains(archiveId);
            }
            return containsScan(value, scanId, archiveId);
        });
    }

    public static boolean containsScan(Object value, Integer scanId, Long archiveId) {
        List<?> rows;
        if (value instanceof ArchiveLookupResult lookup) {
            if (archiveId != null && archiveId.equals(lookup.archiveId())) return true;
            rows = lookup.scans();
        } else if (value instanceof List<?> list) rows = list;
        else return false;
        for (Object item : rows) {
            if (item instanceof Scan scan && (java.util.Objects.equals(scanId, scan.getId())
                    || (archiveId != null && archiveId.equals(scan.getArchiveId())))) return true;
        }
        return false;
    }

    private synchronized void invalidateStored(Predicate<Object> affected) {
        generation++;
        try {
            var entries = getNativeCache().asMap();
            entries.forEach((key, value) -> {
                if (affected.test(value)) entries.remove(key, value);
            });
        } catch (RuntimeException failure) {
            failInvalidation(failure);
            throw failure;
        }
    }

    @Override
    public synchronized void evict(Object key) {
        generation++;
        try {
            super.evict(key);
        } catch (RuntimeException failure) {
            failInvalidation(failure);
            throw failure;
        }
    }

    @Override
    public synchronized boolean evictIfPresent(Object key) {
        generation++;
        try {
            return super.evictIfPresent(key);
        } catch (RuntimeException failure) {
            failInvalidation(failure);
            throw failure;
        }
    }

    @Override
    public synchronized void clear() {
        generation++;
        try {
            super.clear();
            recovered();
        } catch (RuntimeException failure) {
            failInvalidation(failure);
            throw failure;
        }
    }

    @Override
    public synchronized boolean invalidate() {
        generation++;
        try {
            boolean removed = super.invalidate();
            recovered();
            return removed;
        } catch (RuntimeException failure) {
            failInvalidation(failure);
            throw failure;
        }
    }
}
