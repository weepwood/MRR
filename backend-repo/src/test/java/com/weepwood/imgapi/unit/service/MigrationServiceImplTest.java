package com.weepwood.imgapi.unit.service;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.config.GenerationAwareScanCache;
import com.weepwood.imgapi.dto.req.MigrationJobRequest;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.dto.resp.MigrationReadinessDTO;
import com.weepwood.imgapi.dto.resp.MigrationStatisticsDTO;
import com.weepwood.imgapi.dto.resp.OssUploadResult;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.entity.ImageMigrationLog;
import com.weepwood.imgapi.mapper.ImageMigrationLogMapper;
import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.impl.MigrationServiceImpl;
import com.weepwood.imgapi.service.impl.MigrationExecutionFence;
import com.weepwood.imgapi.service.impl.MigrationSourceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;

import java.io.FileNotFoundException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("MigrationServiceImpl OSS 迁移管理测试")
class MigrationServiceImplTest {

    @Mock
    private OssService ossService;
    @Mock
    private ScanMapper scanMapper;
    @Mock
    private ImageMigrationLogMapper migrationLogMapper;
    @Mock
    private MigrationJobMapper migrationJobMapper;
    @Mock
    private MigrationSourceResolver sourceResolver;
    @Mock
    private Executor migrationTaskExecutor;

    @Mock
    private CacheManager cacheManager;

    @Mock
    private MigrationExecutionFence executionFence;
    @Mock
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Mock
    private MigrationExecutionFence.Lease lease;

    @InjectMocks
    private MigrationServiceImpl migrationService;

    @TempDir
    Path tempDir;

    @Test
    void refusesMutationWithoutAcquiredFenceLease() {
        when(executionFence.acquire("reset")).thenReturn(null);
        assertThatThrownBy(() -> migrationService.retryFailedScans(List.of(1)))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(scanMapper, migrationJobMapper, ossService);
    }

    @Test
    void wholeArchiveRequiresShelfForNonUniqueBahBeforeReadingOrClaiming() {
        assertThatThrownBy(() -> migrationService.uploadByBah("0010000000"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("上架号");
        verifyNoInteractions(scanMapper, ossService, sourceResolver);
    }

    @Test
    void wholeArchiveRefusesMissingOrPartialIdentityBeforeAnyObjectAccess() {
        when(scanMapper.resolveManualMigrationArchive("10000000", "77001234")).thenReturn(null, 8L);
        when(scanMapper.hasOutsideActiveScan(8L, true, "77001234")).thenReturn(true);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> migrationService.uploadByBah("10000000", "077001234"))
                    .isInstanceOf(IllegalStateException.class);
        }
        verifyNoInteractions(ossService, sourceResolver);
    }

    @Test
    void wholeArchiveChecksEveryPageBeforeTheFirstUploadAndHonoursLimit() {
        when(scanMapper.resolveManualMigrationArchive("10000000", "77001234")).thenReturn(8L);
        Scan valid = legacyScan(41, "10000000", "synthetic", "77001234");
        Scan conflict = legacyScan(42, "10000000", "synthetic", "77001235");
        valid.setArchiveId(8L);
        conflict.setArchiveId(8L);
        when(scanMapper.findManualMigrationPages(8L, 2001))
                .thenReturn(List.of(valid, conflict), java.util.Collections.nCopies(2001, valid));
        assertThatThrownBy(() -> migrationService.uploadByBah("10000000", "77001234"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> migrationService.uploadByBah("10000000", "77001234"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(ossService, sourceResolver);
    }

    @Test
    void wholeArchivePreservesUniqueLowBahAndRejectsChangedClaim() throws Exception {
        when(scanMapper.resolveManualMigrationArchive("71321", "")).thenReturn(8L);
        Scan page = legacyScan(41, "0071321", "synthetic", "00071321");
        page.setArchiveId(8L);
        when(scanMapper.findManualMigrationPages(8L, 2001)).thenReturn(List.of(page));
        var results = migrationService.uploadByBah("0071321");
        assertThat(results).extracting(OssUploadResult::getStatus).containsExactly("failed");
        verify(scanMapper).claimManualArchivePage(eq(page), anyString());
        verify(sourceResolver, never()).resolve(any());
        verifyNoInteractions(ossService);
    }

    @BeforeEach
    void setUp() {
        lenient().when(executionFence.acquire(anyString())).thenReturn(lease);
        lenient().when(ossService.generatePresignedUrl(anyString()))
                .thenReturn("https://signed.example/image");
        lenient().when(sourceResolver.describe(any())).thenAnswer(invocation -> {
            Scan scan = invocation.getArgument(0);
            return "AUTO:scan:" + (scan == null ? "unknown" : scan.getId());
        });
        lenient().when(scanMapper.markMigrationFailed(any(Scan.class),anyString(),anyString())).thenReturn(1);
        lenient().when(scanMapper.markMigrationRetryWait(any(Scan.class),anyString(),anyString(),any())).thenReturn(1);
        lenient().when(scanMapper.markMigrationWaitingSjh(anyInt())).thenReturn(1);
        lenient().when(scanMapper.markMigrationStarted(any(Scan.class),anyString())).thenReturn(1);
        lenient().when(scanMapper.completeClaimedMigration(any(Scan.class),anyInt(),anyString(),anyString(),anyLong(),anyString())).thenReturn(1);
    }

    @Test
    @DisplayName("失败重置在有活动任务时拒绝，不调用状态更新")
    void retryRejectsActiveJob() {
        MigrationJob active = new MigrationJob();
        active.setId(9L);
        when(migrationJobMapper.findLatestActive()).thenReturn(active);
        assertThatThrownBy(() -> migrationService.retryFailedScans(List.of(1)))
                .isInstanceOf(IllegalStateException.class);
        verify(scanMapper, never()).resetMigrationFailures(any());
    }

    @Test
    @DisplayName("失败重置拒绝空范围与超过1000条的范围")
    void retryRejectsInvalidScope() {
        assertThatThrownBy(() -> migrationService.retryFailedScans(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> migrationService.retryFailedScans(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> migrationService.retryFailedScans(java.util.Arrays.asList(null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        List<Integer> tooMany = java.util.stream.IntStream.rangeClosed(1, 1001).boxed().toList();
        assertThatThrownBy(() -> migrationService.retryFailedScans(tooMany))
                .isInstanceOf(IllegalArgumentException.class);
        verify(scanMapper, never()).resetMigrationFailures(any());
    }

    @Test
    @DisplayName("失败重置去重后提交，并返回实际条件更新条数")
    void retryDeduplicatesAndReportsActualUpdates() {
        when(scanMapper.resetMigrationFailures(List.of(1, 2))).thenReturn(1);
        assertThat(migrationService.retryFailedScans(java.util.Arrays.asList(1, null, 2, 1)))
                .isEqualTo(1);
        verify(scanMapper).resetMigrationFailures(List.of(1, 2));
        verify(migrationTaskExecutor, never()).execute(any());
    }

    @Test
    @DisplayName("已有活动任务时复用任务，不重复启动线程")
    void reusesExistingActiveJob() {
        MigrationJob active = new MigrationJob();
        active.setId(8L);
        active.setStatus("running");
        when(migrationJobMapper.findLatestActive()).thenReturn(active);

        MigrationJob result = migrationService.createMigrationJob(new MigrationJobRequest());

        assertThat(result.getId()).isEqualTo(8L);
        assertThat(result.getReused()).isTrue();
        verify(migrationJobMapper, never()).insert(any());
        verify(migrationTaskExecutor, never()).execute(any());
    }

    @Test
    @DisplayName("全量迁移必须输入固定确认短语")
    void fullMigrationRequiresConfirmation() {
        MigrationJobRequest request = new MigrationJobRequest();
        request.setMode("full");

        assertThatThrownBy(() -> migrationService.createMigrationJob(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("确认全量迁移");
    }

    @Test
    @DisplayName("试迁移不执行全量精确计数，并固定快照上界")
    void createsPilotJobWithoutFullCount() throws Exception {
        MigrationJobRequest request = new MigrationJobRequest();
        request.setMode("pilot");
        request.setLimit(1);

        Scan pending = legacyScan(1, "00789508", "605746", null);
        Path file = createFile("pilot.jpg", new byte[]{1, 2, 3});
        AtomicReference<MigrationJob> persisted = new AtomicReference<>();

        when(scanMapper.findPendingMigration(20)).thenReturn(List.of(pending));
        when(sourceResolver.canRead(pending)).thenReturn(true);
        when(scanMapper.findMaxPendingMigrationId(isNull())).thenReturn(10);
        when(migrationJobMapper.insert(any(MigrationJob.class))).thenAnswer(invocation -> {
            MigrationJob job = invocation.getArgument(0);
            job.setId(7L);
            persisted.set(job);
            return 1;
        });
        when(migrationJobMapper.findById(7L)).thenAnswer(invocation -> persisted.get());
        when(migrationJobMapper.findExecutionState(7L)).thenAnswer(invocation -> executionState(persisted.get()));
        when(migrationJobMapper.isCancelRequested(7L)).thenReturn(false);
        when(migrationJobMapper.markRunning(eq(7L), any(Date.class))).thenAnswer(call->{persisted.get().setStatus("running");return 1;});
        when(migrationJobMapper.updateProgress(eq(7L),anyLong(),anyLong(),any(BigDecimal.class))).thenReturn(1);
        when(migrationJobMapper.complete(eq(7L), eq("completed"), eq(1L), eq(1L), eq(0L),
                any(BigDecimal.class), isNull(), any(Date.class))).thenAnswer(call -> {
            var job = persisted.get();
            job.setStatus(call.getArgument(1));
            job.setProcessedCount(call.getArgument(3));
            job.setFailedCount(call.getArgument(4));
            job.setCompletedAt(call.getArgument(7));
            return 1;
        });
        when(scanMapper.findPendingMigrationAfterId(0, 10, null, 1)).thenReturn(List.of(pending));
        when(sourceResolver.resolve(pending)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        when(ossService.doesObjectExist(anyString())).thenReturn(false);
        when(ossService.uploadMeasured(anyString(), anyString(), anyString()))
                .thenReturn(OssService.PutOutcome.WRITTEN);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(migrationTaskExecutor).execute(any(Runnable.class));

        MigrationJob result = migrationService.createMigrationJob(request);

        assertThat(result.getMode()).isEqualTo("pilot");
        assertThat(result.getMaxScanId()).isEqualTo(10);
        assertThat(result.getTotalCount()).isEqualTo(1);
        verify(scanMapper, never()).countEligibleMigrations(anyInt(), any());
        verify(migrationJobMapper).complete(
                eq(7L),
                eq("completed"),
                eq(1L),
                eq(1L),
                eq(0L),
                any(BigDecimal.class),
                isNull(),
                any(Date.class)
        );
        verify(ossService, times(1)).generatePresignedUrl(anyString());
        // Check again between fetching the batch and uploading its first image.
        verify(migrationJobMapper, times(2)).findExecutionState(7L);
        verify(migrationJobMapper, never()).failManualJob(anyLong());
        verify(migrationJobMapper,times(2)).isCancelRequested(7L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    @DisplayName("上传阻塞期间或进度更新后取消均只完成一次在途写入")
    void cancellationAfterProgressIsNotOverwritten(boolean duringUpload) throws Exception {
        MigrationJobRequest request = new MigrationJobRequest();
        request.setMode("pilot");
        request.setLimit(1);

        Scan pending = legacyScan(2, "00789509", "605747", null);
        Path file = createFile("cancel.jpg", new byte[]{4, 5, 6});
        MigrationJob persisted = new MigrationJob();

        when(scanMapper.findPendingMigration(20)).thenReturn(List.of(pending));
        when(sourceResolver.canRead(pending)).thenReturn(true);
        when(scanMapper.findMaxPendingMigrationId(isNull())).thenReturn(20);
        when(migrationJobMapper.insert(any(MigrationJob.class))).thenAnswer(invocation -> {
            MigrationJob job = invocation.getArgument(0);
            job.setId(9L);
            persisted.setId(job.getId());
            persisted.setTotalCount(job.getTotalCount());
            persisted.setMaxScanId(job.getMaxScanId());
            persisted.setScopeValue(job.getScopeValue());
            return 1;
        });
        when(migrationJobMapper.findById(9L)).thenReturn(persisted);
        when(migrationJobMapper.findExecutionState(9L)).thenAnswer(invocation -> executionState(persisted));
        when(migrationJobMapper.markRunning(eq(9L), any(Date.class))).thenAnswer(call->{persisted.setStatus("running");return 1;});
        when(migrationJobMapper.updateProgress(eq(9L),anyLong(),anyLong(),any(BigDecimal.class))).thenReturn(1);
        when(migrationJobMapper.isCancelRequested(9L)).thenReturn(false, true);
        when(scanMapper.findPendingMigrationAfterId(0, 20, null, 1)).thenReturn(List.of(pending));
        when(sourceResolver.resolve(pending)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        when(ossService.doesObjectExist(anyString())).thenReturn(false);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(migrationTaskExecutor).execute(any(Runnable.class));

        if (duringUpload) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            when(ossService.uploadMeasured(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("upload not released");
                return OssService.PutOutcome.WRITTEN;
            });
            when(migrationJobMapper.requestCancel(9L)).thenAnswer(call -> {
                persisted.setStatus("cancelling");
                persisted.setCancelRequested(true);
                return 1;
            });
            when(migrationJobMapper.isCancelRequested(9L)).thenAnswer(call -> Boolean.TRUE.equals(persisted.getCancelRequested()));
            try (var executor = Executors.newSingleThreadExecutor()) {
                var job = executor.submit(() -> migrationService.createMigrationJob(request));
                try {
                    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(migrationService.cancelMigrationJob(9L).getStatus()).isEqualTo("cancelling");
                    assertThat(job.isDone()).isFalse();
                    verify(lease, never()).close();
                    verify(scanMapper, never()).completeClaimedMigration(any(), anyInt(), anyString(), anyString(), anyLong(), anyString());
                } finally {
                    release.countDown();
                }
                job.get(5, TimeUnit.SECONDS);
            }
            verify(lease).close();
            verify(ossService).uploadMeasured(anyString(), anyString(), anyString());
            verify(scanMapper).completeClaimedMigration(any(), anyInt(), anyString(), anyString(), anyLong(), anyString());
        } else {
            migrationService.createMigrationJob(request);
        }


        verify(migrationJobMapper).updateProgress(eq(9L), eq(1L), eq(0L), any(BigDecimal.class));
        verify(migrationJobMapper).complete(
                eq(9L),
                eq("cancelled"),
                eq(1L),
                eq(1L),
                eq(0L),
                any(BigDecimal.class),
                anyString(),
                any(Date.class)
        );
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "0, retry_wait, SOURCE_EMPTY",
            "4, failed, SOURCE_FORMAT_MISMATCH"
    })
    void actualNginxValidationKeepsItsDiagnosisAndNeverUploads(int length, String status, String code) throws Exception {
        Scan scan = legacyScan(1, "00789508", "605746", null);
        var nginx = org.mockito.Mockito.mock(com.weepwood.imgapi.storage.NginxArchiveImageSource.class);
        var resolver = new com.weepwood.imgapi.service.impl.NginxOnlyMigrationSourceResolver(
                org.mockito.Mockito.mock(com.weepwood.imgapi.storage.ImageStorage.class),
                new com.weepwood.imgapi.config.ImageProperties(), nginx);
        when(nginx.open(any())).thenReturn(new java.io.ByteArrayInputStream(new byte[length]));
        when(scanMapper.findById(1)).thenReturn(scan);
        when(sourceResolver.resolve(scan)).thenAnswer(call -> resolver.resolve(scan));
        var outcome = migrationService.uploadSingleScan(1);

        assertThat(outcome.getStatus()).isEqualTo(status);
        assertThat(outcome.getErrorMessage()).contains(code);
        verifyNoInteractions(ossService);
        if ("failed".equals(status)) {
            verify(scanMapper).markMigrationFailed(eq(scan), anyString(), eq(code));
            verify(scanMapper, never()).markMigrationRetryWait(any(), anyString(), anyString(), any());
        } else {
            verify(scanMapper).markMigrationRetryWait(eq(scan), anyString(), eq(code), any());
            verify(scanMapper, never()).markMigrationFailed(any(), anyString(), anyString());
        }
    }

    @Test
    @DisplayName("所有受控来源均永久缺失时标记永久失败")
    void missingSourceIsMarkedFailed() throws Exception {
        Scan scan = legacyScan(1, "00789508", "605746", null);
        when(scanMapper.findById(1)).thenReturn(scan);
        when(sourceResolver.resolve(scan)).thenThrow(
                new MigrationSourceResolver.SourceResolutionException(
                        "所有受控图片来源均读取失败：文件不存在",
                        true,
                        new FileNotFoundException("missing")
                )
        );

        OssUploadResult result = migrationService.uploadSingleScan(1);

        assertThat(result.getStatus()).isEqualTo("failed");
        assertThat(result.getErrorMessage()).contains("不存在");
        verify(scanMapper).markMigrationStarted(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==1),anyString());
        verify(scanMapper).markMigrationFailed(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==1),anyString(),eq("SOURCE_FILE_UNAVAILABLE"));
        verify(ossService, never()).uploadMeasured(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("OSS 临时异常在最大次数前进入等待下一任务重试")
    void temporaryOssFailureWaitsForNextJobRetry() throws Exception {
        Scan scan = legacyScan(1, "00789508", "605746", null);
        Path file = createFile("test.jpg", new byte[]{1, 2, 3});
        when(scanMapper.findById(1)).thenReturn(scan);
        when(sourceResolver.resolve(scan)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        when(ossService.doesObjectExist(anyString())).thenReturn(false);
        when(ossService.uploadMeasured(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("connection timeout"));

        OssUploadResult result = migrationService.uploadSingleScan(1);

        assertThat(result.getStatus()).isEqualTo("retry_wait");
        verify(scanMapper).markMigrationRetryWait(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==1),anyString(), eq("SOURCE_OR_OSS_TIMEOUT"), any());
        verify(scanMapper, never()).markMigrationFailed(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==1),anyString(),anyString());
    }

    @Test
    @DisplayName("迁移成功后签名 URL 失败不会回滚成功状态")
    void signedUrlFailureDoesNotReclassifySuccessfulMigration() throws Exception {
        Scan scan = legacyScan(3, "00789510", "605748", null);
        scan.setFilename("signed-url.jpg");
        Path file = createFile("signed-url.jpg", new byte[]{7, 8, 9});
        String ossKey = "medical-records/1234/12345678-00789510/signed-url.jpg";

        when(scanMapper.findById(3)).thenReturn(scan);
        when(sourceResolver.resolve(scan)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        when(ossService.doesObjectExist(ossKey)).thenReturn(false);
        when(ossService.uploadMeasured(file.toString(), ossKey, "0123456789abcdef0123456789abcdef"))
                .thenReturn(OssService.PutOutcome.WRITTEN);
        when(ossService.generatePresignedUrl(ossKey))
                .thenThrow(new RuntimeException("sign service unavailable"));

        OssUploadResult result = migrationService.uploadSingleScan(3);

        assertThat(result.getStatus()).isEqualTo("success");
        assertThat(result.getOssUrl()).isNull();
        verify(scanMapper).completeClaimedMigration(eq(scan),eq(1),anyString(),eq(ossKey),eq(3L),eq("0123456789abcdef0123456789abcdef"));
        verify(scanMapper, never()).markMigrationFailed(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==3),anyString(),anyString());
        verify(scanMapper, never()).markMigrationRetryWait(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==3),anyString(), anyString(), any());
    }

    @Test
    void sameKeyInProcessCompetingSourcesNeverOverwriteAndReuseDownloadDigest() throws Exception {
        Scan a=legacyScan(1,"00789508","605746",null);
        Scan b=legacyScan(2,"00789508","605746",null);
        b.setFilename(a.getFilename());
        Path first=createFile("first.jpg",new byte[]{1,2,3});
        Path second=createFile("second.jpg",new byte[]{4,5,6});
        String hashA=org.apache.commons.codec.digest.DigestUtils.md5Hex(new byte[]{1,2,3});
        String hashB=org.apache.commons.codec.digest.DigestUtils.md5Hex(new byte[]{4,5,6});
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        when(sourceResolver.resolve(any(Scan.class))).thenAnswer(call->{
            Scan scan=call.getArgument(0);
            barrier.await(5,TimeUnit.SECONDS);
            return new MigrationSourceResolver.ResolvedSource(scan.getId()==1?first:second,"synthetic",false,scan.getId()==1?hashA:hashB,3L);
        });
        var stored=new AtomicReference<String>();
        when(ossService.doesObjectExist(anyString())).thenAnswer(call->stored.get()!=null);
        when(ossService.uploadMeasured(anyString(),anyString(),anyString())).thenAnswer(call->{
            Thread.sleep(50);
            assertThat(stored.compareAndSet(null,call.getArgument(2))).isTrue();
            return OssService.PutOutcome.WRITTEN;
        });
        when(ossService.verifyUploadIntegrity(anyString(),anyString())).thenAnswer(call->stored.get().equals(call.getArgument(1)));
        var pool=Executors.newFixedThreadPool(2);
        try{
            var one=pool.submit(()->migrationService.uploadLoadedScan(a));
            var two=pool.submit(()->migrationService.uploadLoadedScan(b));
            assertThat(List.of(one.get(10,TimeUnit.SECONDS).getStatus(),two.get(10,TimeUnit.SECONDS).getStatus()))
                .containsExactlyInAnyOrder("success","failed");
            verify(ossService,times(1)).uploadMeasured(anyString(),anyString(),anyString());
            verify(ossService,never()).calculateMd5(anyString());
            verify(ossService,never()).getFileSize(anyString());
            verify(scanMapper,times(1)).markMigrationFailed(any(Scan.class),anyString(),eq("OBJECT_CONFLICT"));
        }finally{pool.shutdownNow();}
    }

    @Test
    void wrappedConditionalCollisionRemainsPermanentConflict()throws Exception{
        Scan scan=legacyScan(1,"00789508","605746",null);
        Path file=createFile("collision.jpg",new byte[]{1,2,3});
        when(sourceResolver.resolve(scan)).thenReturn(new MigrationSourceResolver.ResolvedSource(file,"synthetic",false,"0123456789abcdef0123456789abcdef",3L));
        when(ossService.uploadMeasured(anyString(),anyString(),anyString())).thenThrow(new RuntimeException("redacted",new com.weepwood.imgapi.service.impl.OssServiceImpl.ObjectConflictException()));
        assertThat(migrationService.uploadLoadedScan(scan).getStatus()).isEqualTo("failed");
        verify(scanMapper).markMigrationFailed(eq(scan),anyString(),eq("OBJECT_CONFLICT"));
        verify(scanMapper,never()).markMigrationRetryWait(any(Scan.class),anyString(),anyString(),any());
    }

    @Test
    void historicalMigrationLogCannotSignReassignedObject() {
        var row=new ImageMigrationLog();row.setScanId(3);row.setMigrationStatus("success");row.setOssUrl("old-object");
        Scan current=legacyScan(3,"00789510","605748",null);current.setOssUrl("new-object");
        when(scanMapper.findActiveByIds(List.of(3))).thenReturn(List.of(current));
        migrationService.enrichWithPresignedUrl(row);
        assertThat(row.getOssUrl()).isNull();
        verify(ossService,never()).generatePresignedUrl(anyString());
    }

    @Test
    void deletedScanCannotReceiveOssSignedUrl() {
        Scan scan = legacyScan(3, "00789510", "605748", null);
        scan.setUploadFlag(0);
        scan.setOssUrl("synthetic-object");
        when(scanMapper.findActiveByIds(List.of(3))).thenReturn(List.of());
        assertThat(migrationService.getOssSignedUrl(3)).isNull();
        verify(ossService, never()).generatePresignedUrl(anyString());
    }

    @Test
    void activeMigratedScanStillReceivesOssSignedUrl() {
        Scan scan = legacyScan(3, "00789510", "605748", null);
        scan.setOssUrl("synthetic-object");
        when(scanMapper.findActiveByIds(List.of(3))).thenReturn(List.of(scan));
        assertThat(migrationService.getOssSignedUrl(3)).isEqualTo("https://signed.example/image");
        verify(ossService).generatePresignedUrl("synthetic-object");
    }

    @Test
    void successfulMigrationInvalidatesAllAffectedCacheAliasesOnlyAfterCommit() throws Exception {
        Scan scan = legacyScan(3, "00789510", "605748", null);
        scan.setArchiveId(42L);
        Scan other = legacyScan(8, "00789518", "605749", "12345679");
        other.setArchiveId(43L);
        Map<String, GenerationAwareScanCache> caches = new HashMap<>();
        Map<String, Cache> pendingLookups = new HashMap<>();
        for (String name : CacheConfig.SCAN_QUERY_CACHES) {
            GenerationAwareScanCache cache = new GenerationAwareScanCache(name, Caffeine.newBuilder().maximumSize(1000).build());
            pendingLookups.put(name, cache.lookupView());
            caches.put(name, cache);
            when(cacheManager.getCache(name)).thenReturn(cache);
            if (name.equals(CacheConfig.SCAN_BY_ID)) {
                cache.put(3, scan);
                cache.put(8, other);
            } else {
                Object affected = name.startsWith("scanLookup")
                        ? ArchiveLookupResult.fastPath(List.of(scan), ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT, 42L)
                        : List.of(scan);
                Object unaffected = name.startsWith("scanLookup")
                        ? ArchiveLookupResult.fastPath(List.of(other), ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT, 43L)
                        : List.of(other);
                cache.put("00789510:789510", affected);
                cache.put("789510:789510", affected);
                cache.put("unrelated", unaffected);
            }
        }
        Path file = createFile("3.jpg", new byte[]{7, 8, 9});
        when(scanMapper.findById(3)).thenReturn(scan);
        when(sourceResolver.resolve(scan)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        when(scanMapper.completeClaimedMigration(eq(scan), anyInt(), anyString(), anyString(), eq(3L), anyString())).thenReturn(1);

        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(migrationService.uploadSingleScan(3).getStatus()).isEqualTo("success");
            assertThat(caches.get(CacheConfig.SCAN_BY_ID).get(3)).isNotNull();
            assertThat(caches.get(CacheConfig.SCAN_LOOKUP_BY_CODE).get("00789510:789510")).isNotNull();
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        for (String name : CacheConfig.SCAN_QUERY_CACHES) {
            GenerationAwareScanCache cache = caches.get(name);
            Object key = name.equals(CacheConfig.SCAN_BY_ID) ? 3 : "00789510:789510";
            Scan fresh = legacyScan(3, "00789510", "605748", null);
            fresh.setArchiveId(42L);
            fresh.setOssUrl("synthetic-object");
            Object staleValue = name.equals(CacheConfig.SCAN_BY_ID) ? scan
                    : name.startsWith("scanLookup") ? ArchiveLookupResult.fastPath(List.of(scan), ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT, 42L)
                    : List.of(scan);
            Object freshValue = name.equals(CacheConfig.SCAN_BY_ID) ? fresh
                    : name.startsWith("scanLookup") ? ArchiveLookupResult.fastPath(List.of(fresh), ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT, 42L)
                    : List.of(fresh);
            assertThat(cache.get(key)).isNull();
            // A pre-commit query cannot populate an empty key, or replace a fresh value.
            pendingLookups.get(name).put(key, staleValue);
            assertThat(cache.get(key)).isNull();
            cache.lookupView().put(key, freshValue);
            pendingLookups.get(name).put(key, staleValue);
            assertThat(cache.get(key).get()).isEqualTo(freshValue);
            if (name.equals(CacheConfig.SCAN_BY_ID)) {
                assertThat(cache.get(8)).isNotNull();
            } else {
                assertThat(cache.get("789510:789510")).isNull();
                assertThat(cache.get("unrelated")).isNotNull();
            }
        }
        verify(cacheManager, never()).getCache("ossSignedUrl");
    }

    @Test
    void successfulMigrationWithoutTransactionInvalidatesSingleRecordImmediately() throws Exception {
        Scan scan = legacyScan(3, "00789510", "605748", null);
        CaffeineCache cache = new CaffeineCache(CacheConfig.SCAN_BY_ID, Caffeine.newBuilder().build());
        cache.put(3, scan);
        when(cacheManager.getCache(anyString())).thenAnswer(invocation ->
                Map.of(CacheConfig.SCAN_BY_ID, cache).get(invocation.getArgument(0, String.class)));
        Path file = createFile("3.jpg", new byte[]{7, 8, 9});
        when(scanMapper.findById(3)).thenReturn(scan);
        when(sourceResolver.resolve(scan)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        when(scanMapper.completeClaimedMigration(eq(scan), anyInt(), anyString(), anyString(), eq(3L), anyString())).thenReturn(1);
        assertThat(migrationService.uploadSingleScan(3).getStatus()).isEqualTo("success");
        assertThat(cache.get(3)).isNull();
    }

    @Test
    void cacheFailureDoesNotRetrySuccessfulMigrationAndStillEvictsOtherCaches() throws Exception {
        prepareSuccessfulMigration(1);
        CaffeineCache cache = new CaffeineCache(CacheConfig.SCAN_BY_ID, Caffeine.newBuilder().build());
        cache.put(3, legacyScan(3, "00789510", "605748", null));
        when(cacheManager.getCache(anyString())).thenAnswer(invocation -> {
            String name = invocation.getArgument(0);
            if (CacheConfig.SCAN_BY_BAH.equals(name)) throw new IllegalStateException("cache unavailable");
            return CacheConfig.SCAN_BY_ID.equals(name) ? cache : null;
        });

        assertThat(migrationService.uploadSingleScan(3).getStatus()).isEqualTo("success");
        assertThat(cache.get(3)).isNull();
        verify(scanMapper, never()).markMigrationRetryWait(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==3),anyString(), anyString(), any());
    }

    @Test
    void afterCommitCacheFailureDoesNotEscapeCallbackOrStopOtherEvictions() throws Exception {
        prepareSuccessfulMigration(1);
        CaffeineCache cache = new CaffeineCache(CacheConfig.SCAN_BY_ID, Caffeine.newBuilder().build());
        cache.put(3, legacyScan(3, "00789510", "605748", null));
        when(cacheManager.getCache(anyString())).thenAnswer(invocation -> {
            String name = invocation.getArgument(0);
            if (CacheConfig.SCAN_BY_BAH.equals(name)) throw new IllegalStateException("cache unavailable");
            return CacheConfig.SCAN_BY_ID.equals(name) ? cache : null;
        });
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(migrationService.uploadSingleScan(3).getStatus()).isEqualTo("success");
            assertThat(cache.get(3)).isNotNull();
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            assertThat(cache.get(3)).isNull();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(scanMapper, never()).markMigrationRetryWait(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==3),anyString(), anyString(), any());
    }

    @Test
    void rolledBackMigrationDoesNotEvictScanCaches() throws Exception {
        prepareSuccessfulMigration(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(migrationService.uploadSingleScan(3).getStatus()).isEqualTo("success");
            TransactionSynchronizationManager.getSynchronizations().forEach(
                    synchronization -> synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verifyNoInteractions(cacheManager);
    }

    @Test
    void uncommittedStorageResultMustNotReportSuccessOrSignObject() throws Exception {
        prepareSuccessfulMigration(0);
        var result=migrationService.uploadSingleScan(3);
        assertThat(result.getStatus()).isEqualTo("failed");
        assertThat(result.getOssUrl()).isNull();
        verify(ossService,never()).generatePresignedUrl(anyString());
        verifyNoInteractions(cacheManager);
    }

    @Test void uncertainCommitOnlyReportsSuccessAfterExactCurrentStateConfirmation()throws Exception{
        prepareSuccessfulMigration(null);
        when(scanMapper.completeClaimedMigration(any(Scan.class),anyInt(),anyString(),anyString(),eq(3L),anyString()))
                .thenThrow(new RuntimeException("synthetic commit response lost"));
        when(scanMapper.confirmCompletedMigration(any(Scan.class),anyString(),eq(3L),anyString())).thenReturn(1);
        assertThat(migrationService.uploadSingleScan(3).getStatus()).isEqualTo("success");
        verify(scanMapper).confirmCompletedMigration(any(Scan.class),anyString(),eq(3L),anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void pendingOldReadCannotRepopulateAfterMigrationOrLostAcknowledgement(boolean confirmed) throws Exception {
        prepareSuccessfulMigration(confirmed ? 1 : null);
        if (!confirmed) {
            when(scanMapper.completeClaimedMigration(any(), anyInt(), anyString(), anyString(), eq(3L), anyString()))
                    .thenThrow(new IllegalStateException("synthetic lost acknowledgement"));
            when(scanMapper.confirmCompletedMigration(any(), anyString(), eq(3L), anyString()))
                    .thenThrow(new IllegalStateException("synthetic confirmation unavailable"));
        }
        var cache = new GenerationAwareScanCache(CacheConfig.SCAN_BY_ID,
                Caffeine.newBuilder().maximumSize(100).build());
        when(cacheManager.getCache(CacheConfig.SCAN_BY_ID)).thenReturn(cache);
        var old = legacyScan(3, "00789510", "605748", null);
        var fresh = legacyScan(3, "00789510", "605748", null);
        fresh.setOssUrl("synthetic-new-source");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var stale = executor.submit(() -> cache.lookupView().get(3, () -> {
                entered.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("old read not released");
                return old;
            }));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                var outcome = migrationService.uploadSingleScan(3);
                assertThat(outcome.getStatus()).isEqualTo(confirmed ? "success" : "failed");
                if (!confirmed) assertThat(outcome.getErrorMessage()).contains("结果未知");
            } finally {
                release.countDown();
            }
            assertThat(stale.get(5, TimeUnit.SECONDS)).isEqualTo(old);
            assertThat(cache.lookupView().get(3, () -> fresh).getOssUrl()).isEqualTo("synthetic-new-source");
        }
    }

    @Test void uncertainCommitWithoutExactConfirmationDoesNotClassifyFailureOrSign()throws Exception{
        prepareSuccessfulMigration(null);
        when(scanMapper.completeClaimedMigration(any(Scan.class),anyInt(),anyString(),anyString(),eq(3L),anyString()))
                .thenThrow(new RuntimeException("synthetic commit response lost"));
        when(scanMapper.confirmCompletedMigration(any(Scan.class),anyString(),eq(3L),anyString())).thenReturn(0);
        var result=migrationService.uploadSingleScan(3);
        assertThat(result.getStatus()).isEqualTo("failed");
        assertThat(result.getErrorMessage()).contains("结果未知");
        verify(scanMapper,never()).markMigrationFailed(any(Scan.class),anyString(),anyString());
        verify(scanMapper,never()).markMigrationRetryWait(any(Scan.class),anyString(),anyString(),any());
        verify(ossService,never()).generatePresignedUrl(anyString());
    }

    @Test void startupDoesNotReclaimOtherInstanceByDefault(){
        migrationService.recoverInterruptedMigrationState();
        verify(migrationJobMapper,never()).interruptActiveJobs();
        verify(scanMapper,never()).recoverInterruptedMigrations();
    }

    private void prepareSuccessfulMigration(Integer updated) throws Exception {
        Scan scan = legacyScan(3, "00789510", "605748", null);
        Path file = createFile("3.jpg", new byte[]{7, 8, 9});
        when(scanMapper.findById(3)).thenReturn(scan);
        when(sourceResolver.resolve(scan)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        if(updated!=null)when(scanMapper.completeClaimedMigration(eq(scan), anyInt(), anyString(), anyString(), eq(3L), anyString())).thenReturn(updated);
    }

    @Test
    @DisplayName("原子领取失败时不重复读取和上传")
    void skippedWhenAtomicClaimFails() throws Exception {
        Scan scan = legacyScan(4, "00789511", "605749", null);
        Scan latest = legacyScan(4, "00789511", "605749", null);
        latest.setOssUrl("medical-records/existing.jpg");
        when(scanMapper.findById(4)).thenReturn(scan, latest);
        when(scanMapper.markMigrationStarted(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==4),anyString())).thenReturn(0);

        OssUploadResult result = migrationService.uploadSingleScan(4);

        assertThat(result.getStatus()).isEqualTo("skipped");
        assertThat(result.getOssUrl()).isEqualTo("medical-records/existing.jpg");
        assertThat(result.getOutcome()).isEqualTo(OssUploadResult.Outcome.REGISTERED);
        verifyNoInteractions(cacheManager);
        verify(sourceResolver, never()).resolve(any());
        verify(ossService, never()).uploadMeasured(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("缺少上架号时保留记录等待补齐且不计失败")
    void missingSjhWaitsWithoutClaimingOrRetrying() throws Exception {
        Scan scan = legacyScan(6, "00789513", "605751", null);
        scan.setSjh(null);
        when(scanMapper.findById(6)).thenReturn(scan);

        OssUploadResult result = migrationService.uploadSingleScan(6);

        assertThat(result.getStatus()).isEqualTo("waiting_sjh");
        verify(scanMapper).markMigrationWaitingSjh(6);
        verify(scanMapper, never()).markMigrationStarted(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==6),anyString());
        verify(scanMapper, never()).markMigrationFailed(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==6),anyString(),anyString());
        verify(scanMapper, never()).markMigrationRetryWait(org.mockito.ArgumentMatchers.argThat(v->v!=null&&v.getId()==6),anyString(), anyString(), any());
        verify(sourceResolver, never()).resolve(scan);
        verify(ossService, never()).uploadMeasured(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("高位病案号使用上架号构建 OSS Key")
    void highBahUsesSjhAsDirectoryKey() throws Exception {
        Scan scan = legacyScan(2, "10000001", "605746", "87654321");
        scan.setFilename("high-bah.jpg");
        Path file = createFile("high-bah.jpg", new byte[]{4, 5, 6});
        when(scanMapper.findById(2)).thenReturn(scan);
        when(ossService.uploadMeasured(anyString(), anyString(), anyString())).thenReturn(OssService.PutOutcome.WRITTEN);
        when(sourceResolver.resolve(scan)).thenReturn(resolved(file));
        when(ossService.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        when(ossService.getFileSize(file.toString())).thenReturn(3L);
        when(ossService.doesObjectExist(anyString())).thenReturn(false);

        OssUploadResult result = migrationService.uploadSingleScan(2);

        assertThat(result.getStatus()).isEqualTo("success");
        assertThat(result.getOutcome()).isEqualTo(OssUploadResult.Outcome.WRITTEN);
        verify(ossService).uploadMeasured(
                file.toString(),
                "medical-records/8765/87654321-10000001/high-bah.jpg",
                "0123456789abcdef0123456789abcdef"
        );
    }

    @Test
    void partialArchiveExceptionRefreshesStatsAndFoldersAfterEarlierCommit() throws Exception {
        Scan one = legacyScan(1, "731542", "synthetic", "00731542");
        Scan two = legacyScan(2, "731542", "synthetic", "00731542");
        one.setArchiveId(4L);
        two.setArchiveId(4L);
        when(scanMapper.resolveManualMigrationArchive("731542", "")).thenReturn(4L);
        when(scanMapper.findManualMigrationPages(4L, 2001)).thenReturn(List.of(one, two));
        when(scanMapper.countMigrationStats()).thenReturn(stats(2, 0, 0, 0, 0, 0, 2), stats(2, 1, 0, 0, 0, 0, 1));
        when(scanMapper.findPendingFolders()).thenReturn(List.of(Map.of("cnt", 2)), List.of(Map.of("cnt", 1)));
        when(scanMapper.claimManualArchivePage(eq(one), anyString())).thenReturn(1);
        when(scanMapper.claimManualArchivePage(eq(two), anyString())).thenThrow(new IllegalStateException("synthetic"));
        when(sourceResolver.resolve(one)).thenReturn(new MigrationSourceResolver.ResolvedSource(
                createFile("p1.jpg", new byte[]{1}), "synthetic", false, "0123456789abcdef0123456789abcdef", 1L));
        when(ossService.uploadMeasured(anyString(), anyString(), anyString())).thenReturn(OssService.PutOutcome.WRITTEN);
        when(scanMapper.completeManualArchivePage(eq(one), anyInt(), anyString(), anyString(), anyLong(), anyString())).thenReturn(1);
        assertThat(migrationService.getStatistics().getMigratedCount()).isZero();
        assertThat(migrationService.getPendingFolders().getFirst().get("cnt")).isEqualTo(2);
        assertThatThrownBy(() -> migrationService.uploadByBah("731542")).isInstanceOf(IllegalStateException.class);
        verify(scanMapper).completeManualArchivePage(eq(one), anyInt(), anyString(), anyString(), anyLong(), anyString());
        assertThat(migrationService.getStatistics().getMigratedCount()).isOne();
        assertThat(migrationService.getPendingFolders().getFirst().get("cnt")).isEqualTo(1);
    }

    private static MigrationJobMapper.ExecutionState executionState(MigrationJob job) {
        return new MigrationJobMapper.ExecutionState(job.getStatus(), job.getCancelRequested(), job.getPauseRequested());
    }

    @Test
    void ordinaryBatchCountsUnclaimedAttemptAsIncomplete() {
        var job = new MigrationJob();
        job.setId(7L);
        job.setTotalCount(1L);
        job.setMaxScanId(10);
        job.setStatus("running");
        Scan scan = legacyScan(4, "731542", "synthetic", "00731542");
        when(migrationJobMapper.findById(7L)).thenReturn(job);
        when(migrationJobMapper.findExecutionState(7L)).thenAnswer(invocation -> executionState(job));
        when(migrationJobMapper.markRunning(eq(7L), any(Date.class))).thenReturn(1);
        when(scanMapper.findPendingMigrationAfterId(0, 10, null, 1)).thenReturn(List.of(scan));
        when(scanMapper.markMigrationStarted(eq(scan), anyString())).thenReturn(0);
        when(scanMapper.findById(4)).thenReturn(scan);
        when(migrationJobMapper.updateProgress(eq(7L), eq(1L), eq(1L), any(BigDecimal.class))).thenReturn(1);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(migrationService, "runMigrationJob", 7L);
        verify(migrationJobMapper).complete(eq(7L), eq("completed_with_errors"), eq(1L), eq(1L), eq(1L),
                any(BigDecimal.class), isNull(), any(Date.class));
        verifyNoInteractions(ossService);
    }

    @Test
    @DisplayName("迁移统计复用短期缓存并使用显式 pending 口径")
    void statisticsUseExplicitPendingAndShortCache() {
        when(scanMapper.countMigrationStats()).thenReturn(stats(4, 1, 1, 1, 1, 0, 1));

        MigrationStatisticsDTO first = migrationService.getStatistics();
        MigrationStatisticsDTO second = migrationService.getStatistics();

        assertThat(first.getMigratedCount()).isEqualTo(2);
        assertThat(first.getPendingCount()).isEqualTo(1);
        assertThat(second).isSameAs(first);
        verify(scanMapper, times(1)).countMigrationStats();
    }

    @Test
    void invalidationDuringStatisticsLoadCannotRepublishOldGeneration() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(scanMapper.countMigrationStats()).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("load not released");
            return stats(2, 0, 0, 1, 0, 0, 1);
        }).thenReturn(stats(2, 0, 0, 0, 0, 0, 2));
        when(scanMapper.resetMigrationFailures(List.of(1))).thenReturn(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var old = executor.submit(migrationService::getStatistics);
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(migrationService.retryFailedScans(List.of(1))).isEqualTo(1);
            } finally {
                release.countDown();
            }
            assertThat(old.get(5, TimeUnit.SECONDS).getPendingCount()).isEqualTo(1);
            var fresh = migrationService.getStatistics();
            assertThat(fresh.getPendingCount()).isEqualTo(2);
            assertThat(migrationService.getStatistics()).isSameAs(fresh);
            verify(scanMapper, times(2)).countMigrationStats();
        }
    }

    @Test
    void invalidationDuringFolderLoadCannotRepublishOldGeneration() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Map<String, Object>> previous = List.of(Map.of("folder", "synthetic", "count", 1L));
        List<Map<String, Object>> next = List.of(Map.of("folder", "synthetic", "count", 2L));
        when(scanMapper.findPendingFolders()).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("load not released");
            return previous;
        }).thenReturn(next);
        when(scanMapper.resetMigrationFailures(List.of(1))).thenReturn(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var old = executor.submit(migrationService::getPendingFolders);
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(migrationService.retryFailedScans(List.of(1))).isEqualTo(1);
            } finally {
                release.countDown();
            }
            assertThat(old.get(5, TimeUnit.SECONDS)).isEqualTo(previous);
            var fresh = migrationService.getPendingFolders();
            assertThat(fresh).isEqualTo(next);
            assertThat(migrationService.getPendingFolders()).isSameAs(fresh);
            verify(scanMapper, times(2)).findPendingFolders();
        }
    }

    @Test
    void retryInvalidatesOnlyAfterCommit() {
        when(scanMapper.countMigrationStats())
                .thenReturn(stats(2, 0, 0, 1, 0, 0, 1), stats(2, 0, 0, 0, 0, 0, 2));
        when(scanMapper.resetMigrationFailures(List.of(1))).thenReturn(1);
        var previous = migrationService.getStatistics();
        TransactionSynchronizationManager.initSynchronization();
        try {
            migrationService.retryFailedScans(List.of(1));
            assertThat(migrationService.getStatistics()).isSameAs(previous);
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(migrationService.getStatistics().getPendingCount()).isEqualTo(2);
        verify(scanMapper, times(2)).countMigrationStats();
    }

    @Test
    @DisplayName("迁移前检查抽样支持多来源可读与缺失统计")
    void readinessSamplesResolvedSources() {
        Scan readable = legacyScan(1, "00789508", "605746", null);
        Scan missing = legacyScan(2, "00789509", "605747", null);
        when(scanMapper.countMigrationStats()).thenReturn(stats(2, 0, 0, 0, 0, 0, 2));
        when(scanMapper.findPendingMigration(2)).thenReturn(List.of(readable, missing));
        when(sourceResolver.canRead(readable)).thenReturn(true);
        when(sourceResolver.canRead(missing)).thenReturn(false);
        when(sourceResolver.isLocalBasePathConfigured()).thenReturn(false);
        when(sourceResolver.isLocalBasePathReadable()).thenReturn(false);

        MigrationReadinessDTO readiness = migrationService.getReadiness(2);

        assertThat(readiness.isReady()).isTrue();
        assertThat(readiness.isSourcePathConfigured()).isTrue();
        assertThat(readiness.getSampleReadableCount()).isEqualTo(1);
        assertThat(readiness.getSampleMissingCount()).isEqualTo(1);
        assertThat(readiness.getRecommendedMode()).isEqualTo("pilot");
        assertThat(readiness.getWarnings()).anyMatch(item -> item.contains("缺失"));
    }

    @Test
    void actualListFailureBlocksAutomaticStartEvenWhenPresigningWorks(){
        var probe=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssCapabilityProbe.class);
        when(probe.readinessCheck()).thenReturn(new com.weepwood.imgapi.service.OssCapabilityProbe.ReadCheck("failed","HTTP 403",null,7));
        org.springframework.test.util.ReflectionTestUtils.setField(migrationService,"capabilityProbe",probe);
        MigrationJobRequest request=new MigrationJobRequest();request.setMode("auto");request.setMigrationUnit("archive");
        assertThatThrownBy(()->migrationService.createMigrationJob(request)).isInstanceOf(IllegalStateException.class);
        verify(migrationJobMapper,never()).insert(any());
    }

    @Test
    @DisplayName("执行器拒绝长任务时把任务明确标记失败")
    void executorRejectionMarksJobFailed() {
        MigrationJobRequest request = new MigrationJobRequest();
        request.setMode("pilot");
        request.setLimit(10);
        Scan pending = legacyScan(5, "00789512", "605750", null);

        when(scanMapper.findPendingMigration(20)).thenReturn(List.of(pending));
        when(sourceResolver.canRead(pending)).thenReturn(true);
        when(scanMapper.findMaxPendingMigrationId(isNull())).thenReturn(30);
        when(migrationJobMapper.insert(any(MigrationJob.class))).thenAnswer(invocation -> {
            MigrationJob job = invocation.getArgument(0);
            job.setId(10L);
            return 1;
        });
        doThrow(new RejectedExecutionException("shutdown"))
                .when(migrationTaskExecutor).execute(any(Runnable.class));

        assertThatThrownBy(() -> migrationService.createMigrationJob(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("执行器暂不可用");

        verify(migrationJobMapper).complete(
                eq(10L),
                eq("failed"),
                eq(0L),
                eq(0L),
                eq(0L),
                eq(BigDecimal.ZERO),
                anyString(),
                any(Date.class)
        );
    }

    @Test
    void failedBatchDoesNotPersistInternalExceptionText() {
        var job = new MigrationJob();
        job.setId(7L);
        job.setTotalCount(1L);
        job.setMaxScanId(10);
        job.setStatus("running");
        when(migrationJobMapper.findById(7L)).thenReturn(job);
        when(migrationJobMapper.findExecutionState(7L)).thenAnswer(invocation -> executionState(job));
        when(migrationJobMapper.markRunning(eq(7L), any(Date.class))).thenReturn(1);
        when(scanMapper.findPendingMigrationAfterId(0, 10, null, 1))
                .thenThrow(new IllegalStateException("synthetic-internal-path"));
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(migrationService, "runMigrationJob", 7L);
        verify(migrationJobMapper).complete(eq(7L), eq("failed"), eq(1L), eq(0L), eq(0L),
                any(BigDecimal.class), eq("图片迁移执行失败，请核对任务状态"), any(Date.class));
        verify(lease).close();
    }

    @Test
    void sourceDescriptionFailureDoesNotStrandClaim() {
        var scan = legacyScan(1, "00789508", "605746", null);
        when(sourceResolver.describe(scan)).thenThrow(new IllegalArgumentException("synthetic-internal-path"));
        assertThatThrownBy(() -> migrationService.uploadLoadedScan(scan))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("synthetic-internal-path");
        verify(scanMapper, never()).markMigrationStarted(any(), anyString());
        verify(lease).close();
    }

    @Test
    void invalidRetryIdentifiersNeverReachReset() {
        assertThatThrownBy(() -> migrationService.retryFailedScans(List.of(1, 0, -2)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(scanMapper, never()).resetMigrationFailures(any());
    }

    @Test
    void resumeRejectedAfterCancellationMustNotClaimItIsPaused() {
        when(migrationJobMapper.resumeAuto(7L)).thenReturn(1);
        doThrow(new RejectedExecutionException("synthetic")).when(migrationTaskExecutor).execute(any());
        when(migrationJobMapper.restorePaused(7L)).thenReturn(0);
        assertThatThrownBy(() -> migrationService.resumeMigrationJob(7L))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("核对")
                .hasMessageNotContaining("仍保留暂停");
        verify(lease).close();
    }

    @Test
    void failedSubmissionClosesLeaseAndCancelsLateRunnable() {
        when(migrationJobMapper.resumeAuto(7L)).thenReturn(1);
        var captured = new AtomicReference<Runnable>();
        doAnswer(call -> {
            captured.set(call.getArgument(0));
            throw new IllegalArgumentException("synthetic-internal");
        }).when(migrationTaskExecutor).execute(any());
        assertThatThrownBy(() -> migrationService.resumeMigrationJob(7L))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("synthetic-internal");
        verify(lease).close();
        captured.get().run();
        verify(migrationJobMapper, never()).findById(7L);
    }

    @Test
    void rejectedResumeOnlyReportsPausedAfterConfirmedRestore() {
        when(migrationJobMapper.resumeAuto(7L)).thenReturn(1);
        doThrow(new RejectedExecutionException("synthetic")).when(migrationTaskExecutor).execute(any());
        when(migrationJobMapper.restorePaused(7L)).thenReturn(1);
        assertThatThrownBy(() -> migrationService.resumeMigrationJob(7L))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仍保留暂停");
        verify(lease).close();
    }

    @Test
    void exceptionAfterInlineExecutionCannotSettleTwice() {
        when(migrationJobMapper.resumeAuto(7L)).thenReturn(1);
        doAnswer(call -> {
            call.<Runnable>getArgument(0).run();
            throw new RejectedExecutionException("synthetic");
        }).when(migrationTaskExecutor).execute(any());
        assertThatThrownBy(() -> migrationService.resumeMigrationJob(7L))
                .isInstanceOf(IllegalStateException.class);
        verify(migrationJobMapper, never()).restorePaused(7L);
        verify(lease).close();
    }

    @Test
    void missingGeneratedJobKeyNeverDispatches() {
        Scan pending = legacyScan(5, "00789512", "605750", null);
        when(scanMapper.findPendingMigration(20)).thenReturn(List.of(pending));
        when(sourceResolver.canRead(pending)).thenReturn(true);
        when(scanMapper.findMaxPendingMigrationId(isNull())).thenReturn(30);
        when(migrationJobMapper.insert(any())).thenReturn(1);
        assertThatThrownBy(() -> migrationService.createMigrationJob(new MigrationJobRequest()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("核对");
        verifyNoInteractions(migrationTaskExecutor);
        verify(lease).closeIfNotDispatched();
    }

    @Test
    void invalidArchiveRangeAndAutoLimitDoNotPersistJobs() {
        var request = new MigrationJobRequest();
        request.setMode("batch");
        request.setMigrationUnit("archive");
        request.setMinSjh("00012");
        request.setMaxSjh("9");
        assertThatThrownBy(() -> migrationService.createMigrationJob(request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("最小上架号");
        request.setMode("auto");
        request.setMinSjh(null);
        request.setMaxSjh(null);
        request.setLimit(1);
        assertThatThrownBy(() -> migrationService.createMigrationJob(request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("自动迁移");
        verify(migrationJobMapper, never()).insert(any());
        verifyNoInteractions(migrationTaskExecutor, scanMapper);
    }

    @Test
    void archiveHistoryNormalizesFiltersAndPreservesRawCodeAndOffset() {
        when(migrationJobMapper.listBooks("completed", "000123", 20, 40)).thenReturn(List.of());
        when(migrationJobMapper.countBooks("completed", "000123")).thenReturn(41L);
        var result = migrationService.listArchiveHistory(" completed ", " 000123 ", 3, 20);
        assertThat(result.getTotal()).isEqualTo(41);
        assertThat(result.getPage()).isEqualTo(3);
        verify(migrationJobMapper).listBooks("completed", "000123", 20, 40);
        migrationService.listArchiveHistory(" ", " ", 1, 20);
        verify(migrationJobMapper).listBooks(null, null, 20, 0);
        verify(migrationJobMapper).countBooks(null, null);
    }

    @Test
    void archiveHistoryRejectsBadFiltersAndOverflowBeforeQuery() {
        assertThatThrownBy(() -> migrationService.listArchiveHistory("unknown", null, 1, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> migrationService.listArchiveHistory(null, "1".repeat(65), 1, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> migrationService.listArchiveHistory(null, null, Integer.MAX_VALUE, 10))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(migrationJobMapper);
    }

    @Test
    void archiveHistoryDoesNotCacheFailedOrMutableTrend() {
        var row = new HashMap<String, Object>();
        row.put("completed", 2L);
        when(migrationJobMapper.bookSummary()).thenReturn(Map.of("completed", 2L));
        when(migrationJobMapper.completedBookTrend()).thenThrow(new IllegalStateException("synthetic"))
                .thenReturn(List.of(row));
        assertThatThrownBy(migrationService::archiveHistorySummary).isInstanceOf(IllegalStateException.class);
        var summary = migrationService.archiveHistorySummary();
        row.put("completed", 99L);
        assertThat(migrationService.archiveHistorySummary()).isSameAs(summary)
                .containsEntry("daily", List.of(Map.of("completed", 2L)));
        verify(migrationJobMapper, times(2)).bookSummary();
        verify(migrationJobMapper, times(2)).completedBookTrend();
    }

    @Test
    void scanRetryDoesNotFlushArchiveAttemptHistory() {
        when(migrationJobMapper.bookSummary()).thenReturn(Map.of("completed", 2L));
        when(scanMapper.resetMigrationFailures(List.of(1))).thenReturn(1);
        var summary = migrationService.archiveHistorySummary();
        assertThat(migrationService.retryFailedScans(List.of(1))).isEqualTo(1);
        assertThat(migrationService.archiveHistorySummary()).isSameAs(summary);
        verify(migrationJobMapper).bookSummary();
    }

    @Test
    void automaticPauseDuringHistoryLoadDoesNotRepublishStaleTotals() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(migrationJobMapper.bookSummary()).thenAnswer(call -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("summary not released");
            return Map.of("completed", 1L);
        }).thenReturn(Map.of("completed", 2L));
        var job = new MigrationJob();
        job.setId(10L);
        job.setMode("auto");
        job.setStatus("running");
        job.setMaxScanId(30);
        job.setPauseRequested(true);
        when(migrationJobMapper.setImageConcurrency(10L, 1)).thenReturn(1);
        when(migrationJobMapper.findById(10L)).thenReturn(job);
        when(migrationJobMapper.findExecutionState(10L)).thenAnswer(invocation -> executionState(job));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var old = executor.submit(migrationService::archiveHistorySummary);
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                runResumedAutomaticTask(job.getId());
                verify(migrationJobMapper).pauseAuto(10L, "USER");
            } finally {
                release.countDown();
            }
            assertThat(old.get(5, TimeUnit.SECONDS)).containsEntry("completed", 1L);
            var fresh = migrationService.archiveHistorySummary();
            assertThat(fresh).containsEntry("completed", 2L);
            assertThat(migrationService.archiveHistorySummary()).isSameAs(fresh);
            verify(migrationJobMapper, times(2)).bookSummary();
        }
    }

    @Test
    void interruptionDuringAutomaticRetryWaitPausesBeforeRestoringInterruptFlag() {
        MigrationJob job=new MigrationJob();
        job.setId(10L);job.setMode("auto");job.setStatus("running");job.setMaxScanId(30);
        when(migrationJobMapper.setImageConcurrency(10L,1)).thenReturn(1);
        when(migrationJobMapper.findById(10L)).thenReturn(job);
        when(migrationJobMapper.findExecutionState(10L)).thenAnswer(invocation -> executionState(job));
        when(scanMapper.findAutomaticArchivePlan(eq(10L),eq(30),eq(0),isNull(),eq(0L),anyInt())).thenReturn(List.of());
        when(scanMapper.findNextAutomaticRetry(30)).thenReturn(new Date(System.currentTimeMillis()+60_000));
        when(migrationJobMapper.waitForRetry(eq(10L),any(Date.class))).thenAnswer(invocation->{
            Thread.currentThread().interrupt();return 1;
        });
        when(migrationJobMapper.pauseAuto(10L,"INTERRUPTED")).thenAnswer(invocation->{
            assertThat(Thread.currentThread().isInterrupted()).isFalse();return 0;
        });
        try {
            runResumedAutomaticTask(job.getId());
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(migrationJobMapper).pauseAuto(10L,"INTERRUPTED");
            verify(migrationJobMapper,never()).failAutomaticJob(10L);
            verify(migrationJobMapper,never()).advanceRetryRound(anyLong(),anyInt());
        } finally { Thread.interrupted(); }
    }

    private void runResumedAutomaticTask(Long id) {
        when(migrationJobMapper.resumeAuto(id)).thenReturn(1);
        when(migrationJobMapper.markRunning(eq(id), any(Date.class))).thenReturn(1);
        var task = new AtomicReference<Runnable>();
        doAnswer(call -> {
            task.set(call.getArgument(0));
            return null;
        }).when(migrationTaskExecutor).execute(any());
        migrationService.resumeMigrationJob(id);
        task.get().run();
        verify(lease).close();
    }

    private Scan legacyScan(int id, String bah, String brxh, String sjh) {
        Scan scan = new Scan();
        scan.setId(id);
        scan.setBah(bah);
        scan.setBrxh(brxh);
        scan.setSjh(sjh == null ? "12345678" : sjh);
        scan.setFolder("25.03.15");
        scan.setFilename(id + ".jpg");
        scan.setUploadFlag(1);
        return scan;
    }

    private Path createFile(String name, byte[] content) throws Exception {
        Path file = tempDir.resolve(name);
        Files.write(file, content);
        return file;
    }

    private MigrationSourceResolver.ResolvedSource resolved(Path file) {
        return new MigrationSourceResolver.ResolvedSource(file, file.toString(), false);
    }

    private Map<String, Object> stats(long total,
                                      long migrated,
                                      long verified,
                                      long failed,
                                      long retryWait,
                                      long migrating,
                                      long pending) {
        Map<String, Object> values = new HashMap<>();
        values.put("total", total);
        values.put("migrated", migrated);
        values.put("verified", verified);
        values.put("failed", failed);
        values.put("retry_wait", retryWait);
        values.put("migrating", migrating);
        values.put("pending", pending);
        values.put("waiting_sjh", 0L);
        return values;
    }
}
