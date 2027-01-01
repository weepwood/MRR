package com.weepwood.imgapi.service.impl;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class MigrationSummaryCacheTest {
    @Test
    void ttlBoundaryClockRollbackAndInvalidationForceReloads() {
        var time = new AtomicLong(100);
        var generation = new AtomicLong();
        var loads = new AtomicLong();
        var cache = new MigrationSummaryCache<Long>(15_000, generation, time::get);
        assertThat(cache.get(loads::incrementAndGet)).isEqualTo(1L);
        time.set(15_099);
        assertThat(cache.get(loads::incrementAndGet)).isEqualTo(1L);
        time.set(15_100);
        assertThat(cache.get(loads::incrementAndGet)).isEqualTo(2L);
        time.set(15_099);
        assertThat(cache.get(loads::incrementAndGet)).isEqualTo(3L);
        generation.incrementAndGet();
        assertThat(cache.get(loads::incrementAndGet)).isEqualTo(4L);
    }
}
