package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.cache.CacheManager;

import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("ScanService 搜索缓存测试")
class ScanServiceCacheTest {

    private AnnotationConfigApplicationContext context;
    private ScanMapper scanMapper;
    private ScanService scanService;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigApplicationContext(TestConfig.class);
        scanMapper = context.getBean(ScanMapper.class);
        scanService = context.getBean(ScanService.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void securitySensitiveLookupBypassesWarmCollectionCache() {
        Scan old=new Scan(); old.setId(1); old.setBah("123");
        Scan current=new Scan(); current.setId(2); current.setBah("123");
        when(scanMapper.findByCode("123","123","","")).thenReturn(List.of(old),List.of(current));
        assertThat(scanService.getImageListByCode("123","123","","")).containsExactly(old);
        assertThat(scanService.getFreshImageListByCode("123","123","","")).containsExactly(current);
        assertThat(scanService.getImageListByCode("123","123","","")).containsExactly(old);
        verify(scanMapper,times(2)).findByCode("123","123","","");
    }

    @Test
    @DisplayName("相同病案号和上架号组合只查询数据库一次")
    void cachesArchiveSearchResult() {
        Scan scan = new Scan();
        scan.setId(1);
        scan.setBah("10000001");
        scan.setSjh("00000123");
        when(scanMapper.findByCode("10000001", "10000001", "00000123", "123"))
                .thenReturn(List.of(scan));

        List<Scan> first = scanService.getImageListByCode("10000001", "10000001", "00000123", "123");
        List<Scan> second = scanService.getImageListByCode("10000001", "10000001", "00000123", "123");

        assertThat(first).containsExactly(scan);
        assertThat(second).containsExactly(scan);
        verify(scanMapper, times(1)).findByCode("10000001", "10000001", "00000123", "123");
    }

    @Test
    void rejectedArchiveResultDoesNotPoisonCollectionCache() {
        Scan wrong = new Scan();
        wrong.setId(1);
        wrong.setBah("10000002");
        wrong.setSjh("20000001");
        Scan valid = new Scan();
        valid.setId(2);
        valid.setBah("10000001");
        valid.setSjh("20000001");
        when(scanMapper.findByCode("10000001","10000001","20000001","20000001"))
                .thenReturn(List.of(wrong),List.of(valid));
        org.assertj.core.api.Assertions.assertThatThrownBy(()->
                scanService.getImageListByCode("10000001","10000001","20000001","20000001"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        assertThat(scanService.getImageListByCode("10000001","10000001","20000001","20000001")).containsExactly(valid);
        assertThat(scanService.getImageListByCode("10000001","10000001","20000001","20000001")).containsExactly(valid);
        verify(scanMapper,times(2)).findByCode("10000001","10000001","20000001","20000001");
    }

    @Test
    @DisplayName("查询策略与影像结果一起缓存")
    void cachesArchiveLookupMetadata() {
        Scan scan = new Scan();
        scan.setId(1);
        scan.setArchiveId(42L);
        scan.setBah("789508");
        when(scanMapper.resolveArchiveId("00789508", "")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of(scan));

        ArchiveLookupResult first = scanService.getImageLookupByCode("00789508", "789508", "", "");
        ArchiveLookupResult second = scanService.getImageLookupByCode("00789508", "789508", "", "");

        assertThat(first.strategy()).isEqualTo(ARCHIVE_ID_EXACT);
        assertThat(second.strategy()).isEqualTo(ARCHIVE_ID_EXACT);
        assertThat(second.archiveId()).isEqualTo(42L);
        verify(scanMapper, times(1)).resolveArchiveId("00789508", "");
        verify(scanMapper, times(1)).findActiveByArchiveId(42L);
    }

    @Test
    @DisplayName("空查询结果不缓存，避免导入新数据后长期不可见")
    void doesNotCacheEmptyArchiveSearchResult() {
        when(scanMapper.findByCode("10000001", "10000001", "00000123", "123"))
                .thenReturn(List.of());

        scanService.getImageListByCode("10000001", "10000001", "00000123", "123");
        scanService.getImageListByCode("10000001", "10000001", "00000123", "123");

        verify(scanMapper, times(2)).findByCode("10000001", "10000001", "00000123", "123");
    }

    @Test
    @DisplayName("修改图片类型后清理组合搜索缓存")
    void evictsArchiveSearchCacheAfterImageTypeUpdate() {
        Scan scan = new Scan();
        scan.setId(1);
        scan.setBah("10000001");
        scan.setSjh("00000123");
        when(scanMapper.findByCode("10000001", "10000001", "00000123", "123"))
                .thenReturn(List.of(scan));
        when(context.getBean(com.weepwood.imgapi.service.ImageTypeService.class).manual(1, 2)).thenAnswer(call -> {
            com.weepwood.imgapi.config.ScanQueryCacheInvalidation.afterCommit(context.getBean(CacheManager.class));
            return 1;
        });

        scanService.getImageListByCode("10000001", "10000001", "00000123", "123");
        scanService.getImageListByCode("10000001", "10000001", "00000123", "123");
        scanService.updateImageType(1, 2);
        scanService.getImageListByCode("10000001", "10000001", "00000123", "123");

        verify(scanMapper, times(2)).findByCode("10000001", "10000001", "00000123", "123");
    }

    @Test
    void proxiedScanMutationDoesNotClearBeforeOuterCommit() {
        var cache=context.getBean(CacheManager.class).getCache(CacheConfig.SCAN_BY_ID);
        var old=new Scan(); old.setId(1);
        cache.put(1,old);
        when(scanMapper.softDeleteById(1)).thenReturn(1);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(scanService.softDeleteById(1)).isTrue();
            assertThat(cache.get(1).get()).isEqualTo(old);
            var callbacks=org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            assertThat(callbacks).hasSize(1);
            callbacks.forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
            assertThat(cache.get(1)).isNull();
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void transactionLookupBypassesAllFiveWarmCaches() {
        var old=new Scan(); old.setId(1); old.setBah("123");
        var current=new Scan(); current.setId(2); current.setBah("123");
        when(scanMapper.findById(1)).thenReturn(old,current);
        when(scanMapper.findBAH("123","123")).thenReturn(List.of(old),List.of(old),List.of(current),List.of(current));
        when(scanMapper.findByCode("123","123","","")).thenReturn(List.of(old),List.of(old),List.of(current),List.of(current));
        assertThat(scanService.findById(1)).isEqualTo(old);
        assertThat(scanService.getImageListByBAH("123","123")).containsExactly(old);
        assertThat(scanService.getImageLookupByBAH("123","123").scans()).containsExactly(old);
        assertThat(scanService.getImageListByCode("123","123","","")).containsExactly(old);
        assertThat(scanService.getImageLookupByCode("123","123","","").scans()).containsExactly(old);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(scanService.findById(1)).isEqualTo(current);
            assertThat(scanService.getImageListByBAH("123","123")).containsExactly(current);
            assertThat(scanService.getImageLookupByBAH("123","123").scans()).containsExactly(current);
            assertThat(scanService.getImageListByCode("123","123","","")).containsExactly(current);
            assertThat(scanService.getImageLookupByCode("123","123","","").scans()).containsExactly(current);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(scanService.findById(1)).isEqualTo(old);
        assertThat(scanService.getImageListByBAH("123","123")).containsExactly(old);
        assertThat(scanService.getImageLookupByBAH("123","123").scans()).containsExactly(old);
        assertThat(scanService.getImageListByCode("123","123","","")).containsExactly(old);
        assertThat(scanService.getImageLookupByCode("123","123","","").scans()).containsExactly(old);
        verify(scanMapper,times(2)).findById(1);
        verify(scanMapper,times(4)).findBAH("123","123");
        verify(scanMapper,times(4)).findByCode("123","123","","");
    }

    @Test
    void transactionColdReadsNeverPublishAndDoNotShareInflightWithOrdinaryReaders() throws Exception {
        var uncommitted=new Scan(); uncommitted.setId(1); uncommitted.setBah("123");
        var committed=new Scan(); committed.setId(1); committed.setBah("456");
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        when(scanMapper.findById(1)).thenAnswer(call->{
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                entered.countDown();
                if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("not released");
                return uncommitted;
            }
            return committed;
        });
        var executor=Executors.newSingleThreadExecutor();
        try {
            var task=executor.submit(()->{
                org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
                try { return scanService.findById(1); }
                finally { org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false); }
            });
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(scanService.findById(1)).isEqualTo(committed);
            release.countDown();
            assertThat(task.get(5,TimeUnit.SECONDS)).isEqualTo(uncommitted);
            assertThat(scanService.findById(1)).isEqualTo(committed);
            verify(scanMapper,times(2)).findById(1);
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test
    void readOnlySnapshotCannotRepopulateAfterInvalidation() {
        var old=new Scan(); old.setId(1); old.setBah("123");
        var current=new Scan(); current.setId(1); current.setBah("456");
        var cache=context.getBean(CacheManager.class).getCache(CacheConfig.SCAN_BY_ID);
        when(scanMapper.findById(1)).thenReturn(old,old,current);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        org.springframework.transaction.support.TransactionSynchronizationManager.setCurrentTransactionReadOnly(true);
        try {
            assertThat(scanService.findById(1)).isEqualTo(old);
            cache.clear();
            assertThat(scanService.findById(1)).isEqualTo(old);
            assertThat(cache.get(1)).isNull();
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(scanService.findById(1)).isEqualTo(current);
        assertThat(scanService.findById(1)).isEqualTo(current);
        verify(scanMapper,times(3)).findById(1);
    }

    @Test
    void synchronizationOnlyScopeBypassesAndDoesNotPublishColdLookup() {
        var old=new Scan(); old.setId(1);
        var fresh=new Scan(); fresh.setId(1); fresh.setBah("123");
        when(scanMapper.findById(1)).thenReturn(old,fresh);
        var cache=context.getBean(CacheManager.class).getCache(CacheConfig.SCAN_BY_ID);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(scanService.findById(1)).isEqualTo(old);
            assertThat(cache.get(1)).isNull();
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(scanService.findById(1)).isEqualTo(fresh);
    }

    @Test
    void callerAndMapperMutationsCannotChangeCachedScanOrMutableDates() {
        var source=new Scan(); source.setId(1); source.setBah("123");
        source.setUploadDate(new java.util.Date(1234));
        source.setMigratedAt(new java.sql.Timestamp(5678));
        source.setMigrationUpdatedAt(new java.util.Date(9012));
        source.setMigrationNextRetryAt(new java.util.Date(3456));
        when(scanMapper.findById(1)).thenReturn(source);
        var first=scanService.findById(1);
        first.setBah("456"); first.getUploadDate().setTime(0);
        source.getMigratedAt().setTime(0);
        source.getMigrationUpdatedAt().setTime(0);
        source.getMigrationNextRetryAt().setTime(0);
        var second=scanService.findById(1);
        assertThat(second).isNotSameAs(first).isNotSameAs(source);
        assertThat(second.getBah()).isEqualTo("123");
        assertThat(second.getUploadDate().getTime()).isEqualTo(1234);
        assertThat(second.getMigratedAt().getTime()).isEqualTo(5678);
        assertThat(second.getMigrationUpdatedAt().getTime()).isEqualTo(9012);
        assertThat(second.getMigrationNextRetryAt().getTime()).isEqualTo(3456);
        second.setBah("789");
        assertThat(scanService.findById(1).getBah()).isEqualTo("123");
        verify(scanMapper,times(1)).findById(1);
    }

    @Test
    void listAndLookupMetadataDoNotShareMutableScanElements() {
        var source=new Scan(); source.setId(1); source.setBah("123"); source.setArchiveId(42L);
        when(scanMapper.resolveArchiveId("123","")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of(source));
        var first=scanService.getImageListByBAH("123","123");
        var metadata=scanService.getImageLookupByBAH("123","123");
        first.getFirst().setArchiveId(99L);
        metadata.scans().getFirst().setBah("456");
        assertThat(scanService.getImageListByBAH("123","123").getFirst().getArchiveId()).isEqualTo(42L);
        assertThat(scanService.getImageLookupByBAH("123","123").scans().getFirst().getBah()).isEqualTo("123");
        assertThat(scanService.getImageLookupByBAH("123","123").archiveId()).isEqualTo(42L);
        verify(scanMapper,times(2)).findActiveByArchiveId(42L);
    }

    @Test
    void inFlightIdLookupCannotRepopulateAfterEviction() throws Exception {
        Scan old = new Scan();
        old.setId(1);
        Scan fresh = new Scan();
        fresh.setId(1);
        fresh.setOssUrl("synthetic-object");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(scanMapper.findById(1)).thenAnswer(invocation -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("query not released");
            return old;
        }).thenReturn(fresh);
        var cache = context.getBean(CacheManager.class).getCache(CacheConfig.SCAN_BY_ID);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(() -> scanService.findById(1));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            cache.evict(1);
            release.countDown();
            assertThat(pending.get(5, TimeUnit.SECONDS)).isEqualTo(old);
            assertThat(scanService.findById(1)).isEqualTo(fresh);
            assertThat(scanService.findById(1)).isEqualTo(fresh);
            verify(scanMapper, times(2)).findById(1);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void inFlightArchiveLookupCannotRepopulateAfterClear() throws Exception {
        Scan old = new Scan();
        old.setId(1);
        Scan fresh = new Scan();
        fresh.setId(1);
        fresh.setOssUrl("synthetic-object");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        old.setBah("1");
        fresh.setBah("1");
        when(scanMapper.findByCode("1", "1", "", "")).thenAnswer(invocation -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("query not released");
            return List.of(old);
        }).thenReturn(List.of(fresh));
        var cache = context.getBean(CacheManager.class).getCache(CacheConfig.SCAN_BY_CODE);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(() -> scanService.getImageListByCode("1", "1", "", ""));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            cache.clear();
            release.countDown();
            assertThat(pending.get(5, TimeUnit.SECONDS)).containsExactly(old);
            assertThat(scanService.getImageListByCode("1", "1", "", "")).containsExactly(fresh);
            assertThat(scanService.getImageListByCode("1", "1", "", "")).containsExactly(fresh);
            verify(scanMapper, times(2)).findByCode("1", "1", "", "");
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void recordsConcurrentColdMissAndWarmHitBaseline() throws Exception {
        final int workers = 8;
        var scan = new Scan();
        scan.setId(1);
        var started = new CountDownLatch(workers);
        var release = new CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        when(scanMapper.findById(1)).thenAnswer(invocation -> {
            calls.incrementAndGet();
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("cold miss not released");
            return scan;
        });
        var executor = Executors.newFixedThreadPool(workers);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<Scan>>();
            for (int i = 0; i < workers; i++) tasks.add(executor.submit(() -> scanService.findById(1)));
            // Measure the current non-sync cache. Future coalescing is allowed to reduce loads.
            started.await(1, TimeUnit.SECONDS);
            release.countDown();
            var references=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Scan,Boolean>());
            for (var task : tasks) {
                var result=task.get(5, TimeUnit.SECONDS);
                assertThat(result).isEqualTo(scan);
                references.add(result);
            }
            assertThat(references).hasSize(workers);
            int coldLoads = calls.get();
            assertThat(coldLoads).isEqualTo(1);
            tasks.clear();
            for (int i = 0; i < workers; i++) tasks.add(executor.submit(() -> scanService.findById(1)));
            for (var task : tasks) assertThat(task.get(5, TimeUnit.SECONDS)).isEqualTo(scan);
            assertThat(calls.get()).isEqualTo(coldLoads);
            System.out.printf("SYNTHETIC_CACHE_BASELINE concurrency=%d cold_mapper_calls=%d warm_mapper_calls=%d%n",
                    workers, coldLoads, calls.get() - coldLoads);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void newGenerationDoesNotJoinBlockedOldLoad() throws Exception {
        var old = new Scan(); old.setId(1);
        var fresh = new Scan(); fresh.setId(1); fresh.setOssUrl("synthetic-fresh");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(scanMapper.findById(1)).thenAnswer(call -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("not released");
            return old;
        }).thenReturn(fresh);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> scanService.findById(1));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            context.getBean(CacheManager.class).getCache(CacheConfig.SCAN_BY_ID).evict(1);
            assertThat(executor.submit(() -> scanService.findById(1)).get(2, TimeUnit.SECONDS)).isEqualTo(fresh);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(old);
            assertThat(scanService.findById(1)).isEqualTo(fresh);
            verify(scanMapper, times(2)).findById(1);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void failedAndNullLoadsAreNotRetained() {
        var fresh = new Scan(); fresh.setId(1);
        when(scanMapper.findById(1)).thenThrow(new IllegalStateException("synthetic failure"))
                .thenReturn(null).thenReturn(fresh);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> scanService.findById(1))
                .isInstanceOf(IllegalStateException.class);
        assertThat(scanService.findById(1)).isNull();
        assertThat(scanService.findById(1)).isEqualTo(fresh);
        assertThat(scanService.findById(1)).isEqualTo(fresh);
        verify(scanMapper, times(3)).findById(1);
    }

    @Test
    void blockedKeyDoesNotBlockAnotherKey() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var a = new Scan(); a.setId(1);
        var b = new Scan(); b.setId(2);
        when(scanMapper.findById(1)).thenAnswer(call -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("not released");
            return a;
        });
        when(scanMapper.findById(2)).thenReturn(b);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> scanService.findById(1));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.submit(() -> scanService.findById(2)).get(2, TimeUnit.SECONDS)).isEqualTo(b);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(a);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentFailureIsBroadcastOnceAndNextLoadRecovers() throws Exception {
        int concurrency = 8;
        var ready = new CountDownLatch(concurrency);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var threads = new java.util.concurrent.CopyOnWriteArrayList<Thread>();
        var failure = new IllegalStateException("synthetic failure");
        var fresh = new Scan(); fresh.setId(1);
        when(scanMapper.findById(1)).thenAnswer(call -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("not released");
                throw failure;
            }
            return fresh;
        });
        var executor = Executors.newFixedThreadPool(concurrency);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<Scan>>();
            for (int i = 0; i < concurrency; i++) tasks.add(executor.submit(() -> {
                threads.add(Thread.currentThread());
                ready.countDown();
                return scanService.findById(1);
            }));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (threads.stream().anyMatch(t -> t.getState() != Thread.State.WAITING
                    && t.getState() != Thread.State.TIMED_WAITING) && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertThat(threads).allMatch(t -> t.getState() == Thread.State.WAITING
                    || t.getState() == Thread.State.TIMED_WAITING);
            release.countDown();
            for (var task : tasks) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> task.get(5, TimeUnit.SECONDS))
                        .isInstanceOf(java.util.concurrent.ExecutionException.class).hasCause(failure);
            }
            assertThat(calls.get()).isEqualTo(1);
            assertThat(scanService.findById(1)).isEqualTo(fresh);
            assertThat(calls.get()).isEqualTo(2);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Configuration
    @Import(CacheConfig.class)
    static class TestConfig {

        @Bean
        ScanMapper scanMapper() {
            return mock(ScanMapper.class);
        }

        @Bean
        com.weepwood.imgapi.service.ImageTypeService imageTypes() {
            return mock(com.weepwood.imgapi.service.ImageTypeService.class);
        }

        @Bean
        ScanService scanService(ScanMapper scanMapper,com.weepwood.imgapi.service.ImageTypeService imageTypes,CacheManager cacheManager) {
            return new ScanServiceImpl(scanMapper,imageTypes, org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), cacheManager);
        }
    }
}
