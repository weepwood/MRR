package com.weepwood.imgapi.service.impl;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One migration summary per instance. Invalidating a generation never waits for a query. */
final class MigrationSummaryCache<T> {
    private record Snapshot<T>(T value, long loadedAt, long generation) {
        boolean usable(long now, long currentGeneration, long ttlMillis) {
            return generation == currentGeneration && now >= loadedAt && now - loadedAt < ttlMillis;
        }
    }

    private final long ttlMillis;
    private final AtomicLong generation;
    private final LongSupplier clock;
    private volatile Snapshot<T> cached;

    MigrationSummaryCache(long ttlMillis, AtomicLong generation) {
        this(ttlMillis, generation, System::currentTimeMillis);
    }

    MigrationSummaryCache(long ttlMillis, AtomicLong generation, LongSupplier clock) {
        this.ttlMillis = ttlMillis;
        this.generation = generation;
        this.clock = clock;
    }

    T get(Supplier<T> load) {
        var snapshot = cached;
        if (snapshot != null && snapshot.usable(clock.getAsLong(), generation.get(), ttlMillis)) {
            return snapshot.value();
        }
        synchronized (this) {
            long now = clock.getAsLong();
            long version = generation.get();
            snapshot = cached;
            if (snapshot != null && snapshot.usable(now, version, ttlMillis)) {
                return snapshot.value();
            }
            T value = load.get();
            // A concurrent invalidation makes this result usable only by the original reader.
            if (version == generation.get()) {
                cached = new Snapshot<>(value, now, version);
            }
            return value;
        }
    }
}
