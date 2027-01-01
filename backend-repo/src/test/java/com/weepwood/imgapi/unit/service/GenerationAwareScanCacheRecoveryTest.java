package com.weepwood.imgapi.unit.service;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.config.GenerationAwareScanCache;
import com.weepwood.imgapi.entity.Scan;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GenerationAwareScanCacheRecoveryTest {
    @Test
    void oversizedListsAreReturnedInFullWithoutRetainingThem() {
        var cache = new GenerationAwareScanCache(CacheConfig.SCAN_BY_BAH, Caffeine.newBuilder().build());
        var rows = java.util.Collections.nCopies(10_001, row("1"));
        assertThat(cache.get("huge", () -> rows)).hasSize(10_001);
        assertThat(cache.get("huge")).isNull();
        cache.put("another", rows);
        assertThat(cache.get("another")).isNull();
        cache.put("small", rows.subList(0, 1));
        assertThat(cache.get("small")).isNotNull();
        assertThat(cache.lookupView().putIfAbsent("small", rows)).isNotNull();
        cache.lookupView().put("small", rows);
        assertThat(cache.get("small")).isNull();
    }

    @Test
    void archiveReadsRequestBoundedJdbcFetchesWithoutLimitingTheResult() {
        var methods = java.util.Arrays.stream(com.weepwood.imgapi.mapper.ScanMapper.class.getDeclaredMethods())
                .filter(m -> java.util.Set.of("findBAH", "findByCode", "findActiveByArchiveId").contains(m.getName()))
                .toList();
        assertThat(methods).hasSize(3).allSatisfy(method -> {
            var options = method.getAnnotation(org.apache.ibatis.annotations.Options.class);
            assertThat(options).isNotNull();
            assertThat(options.fetchSize()).isBetween(1, 512);
        });
    }

    @Test
    void migrationCanEvictAWholeArchiveOrAnUnlinkedPageWithoutLosingOtherEntries() {
        var cache = new GenerationAwareScanCache(CacheConfig.SCAN_BY_BAH, Caffeine.newBuilder().build());
        var scan = row("1");
        scan.setArchiveId(77L);
        cache.put("linked", java.util.Collections.nCopies(120, scan));
        var other = row("2");
        other.setId(42);
        cache.put("other", java.util.Collections.nCopies(120, other));
        cache.invalidateScan(5, 77L);
        assertThat(cache.get("linked")).isNull();
        assertThat(cache.get("other")).isNotNull();
        cache.invalidateScan(42, null);
        assertThat(cache.get("other")).isNull();
    }

    private static Scan row(String bah) {
        var scan=new Scan(); scan.setId(1); scan.setBah(bah); return scan;
    }

    @Test
    void failedFullClearBypassesExistingEntriesUntilSuccessfulFullClear() {
        var nativeCache=spy(Caffeine.newBuilder().maximumSize(10).build());
        var cache=new GenerationAwareScanCache(CacheConfig.SCAN_BY_ID,nativeCache);
        var old=row("123");
        var current=row("456");
        cache.put(1,old);
        var previous=cache.lookupView();
        doThrow(new IllegalStateException("synthetic")).doCallRealMethod().when(nativeCache).invalidateAll();
        assertThatThrownBy(cache::clear).isInstanceOf(IllegalStateException.class);
        assertThat(cache.isBypassed()).isTrue();
        assertThat(nativeCache.getIfPresent(1)).isEqualTo(old);
        assertThat(cache.get(1)).isNull();
        assertThat(previous.get(1)).isNull();
        assertThat(previous.get(1,()->current)).isEqualTo(current);
        cache.lookupView().put(1,current);
        assertThat(nativeCache.getIfPresent(1)).isEqualTo(old);
        cache.evict(99);
        assertThat(cache.isBypassed()).isTrue();
        cache.clear();
        assertThat(cache.isBypassed()).isFalse();
        previous.put(1,old);
        assertThat(cache.get(1)).isNull();
        assertThat(cache.lookupView().get(1,()->current)).isEqualTo(current);
        assertThat(cache.get(1).get()).isEqualTo(current);
    }

    @Test
    void failedSelectiveInvalidationQuarantinesAllKeysAndFullClearRecovers() {
        var cache=new GenerationAwareScanCache(CacheConfig.SCAN_BY_ID,Caffeine.newBuilder().build());
        cache.put(1,row("123"));
        cache.put(2,row("456"));
        assertThatThrownBy(()->cache.invalidateMatching(value->{throw new IllegalStateException("synthetic");}))
                .isInstanceOf(IllegalStateException.class);
        assertThat(cache.isBypassed()).isTrue();
        assertThat(cache.get(1)).isNull();
        assertThat(cache.get(2)).isNull();
        cache.invalidateMatching(value->true);
        assertThat(cache.isBypassed()).isTrue();
        cache.invalidate();
        assertThat(cache.isBypassed()).isFalse();
    }

    @Test
    void directPutAndLookupViewReadsDoNotExposeStoredReferences() {
        var cache=new GenerationAwareScanCache(CacheConfig.SCAN_BY_ID,Caffeine.newBuilder().build());
        var source=row("123");
        cache.put(1,source);
        source.setBah("456");
        var first=cache.lookupView().get(1,Scan.class);
        first.setBah("789");
        assertThat(cache.get(1,Scan.class).getBah()).isEqualTo("123");
    }

    @Test
    void warmSnapshotCopyDoesNotBlockOtherKeysOrInvalidation() throws Exception {
        var nativeCache = Caffeine.newBuilder().build();
        var cache = new GenerationAwareScanCache(CacheConfig.SCAN_BY_ID, nativeCache);
        var copying = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        // Block only the copy of an already stored value, without blocking Caffeine itself.
        nativeCache.put(1, blockingScan(copying, release));
        var other = row("456");
        cache.put(2, other);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var warmRead = executor.submit(() -> cache.lookupView().get(1, () -> {
                throw new AssertionError("warm read reloaded");
            }));
            assertThat(copying.await(2, TimeUnit.SECONDS)).isTrue();
            var independent = executor.submit(() -> {
                assertThat(cache.lookupView().get(2, () -> row("789"))).isEqualTo(other);
                cache.clear();
            });
            independent.get(2, TimeUnit.SECONDS);
            release.countDown();
            assertThat(warmRead.get(2, TimeUnit.SECONDS)).isInstanceOf(Scan.class);
            assertThat(cache.get(1)).isNull();
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void invalidationFencesAPutWhileItsSnapshotIsBeingCopied() throws Exception {
        var cache = new GenerationAwareScanCache(CacheConfig.SCAN_BY_ID, Caffeine.newBuilder().build());
        var view = cache.lookupView();
        var copying = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var put = executor.submit(() -> view.put(1, blockingScan(copying, release)));
            assertThat(copying.await(2, TimeUnit.SECONDS)).isTrue();
            executor.submit(cache::clear).get(2, TimeUnit.SECONDS);
            release.countDown();
            put.get(2, TimeUnit.SECONDS);
            assertThat(cache.get(1)).isNull();
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    private static Scan blockingScan(CountDownLatch copying, CountDownLatch release) {
        return new Scan() {
            @Override
            public Integer getId() {
                copying.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("copy was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                return 1;
            }
        };
    }
}
