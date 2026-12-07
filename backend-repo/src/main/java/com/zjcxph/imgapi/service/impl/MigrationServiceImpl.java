package com.zjcxph.imgapi.service.impl;

import com.zjcxph.imgapi.config.CacheConfig;
import com.zjcxph.imgapi.config.GenerationAwareScanCache;
import com.zjcxph.imgapi.dto.req.MigrationJobRequest;
import com.zjcxph.imgapi.dto.resp.ArchiveLookupResult;
import com.zjcxph.imgapi.dto.resp.MigrationReadinessDTO;
import com.zjcxph.imgapi.dto.resp.MigrationStatisticsDTO;
import com.zjcxph.imgapi.dto.resp.OssUploadResult;
import com.zjcxph.imgapi.dto.resp.PageResult;
import com.zjcxph.imgapi.entity.ImageMigrationLog;
import com.zjcxph.imgapi.entity.MigrationJob;
import com.zjcxph.imgapi.entity.MigrationArchiveRecord;
import com.zjcxph.imgapi.entity.Scan;
import com.zjcxph.imgapi.mapper.ImageMigrationLogMapper;
import com.zjcxph.imgapi.mapper.MigrationJobMapper;
import com.zjcxph.imgapi.mapper.ScanMapper;
import com.zjcxph.imgapi.service.MigrationService;
import com.zjcxph.imgapi.service.OssService;
import com.zjcxph.imgapi.utils.AuthContext;
import com.zjcxph.imgapi.utils.MedicalRecordCodeUtils;
import com.zjcxph.imgapi.utils.PaginationUtils;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class MigrationServiceImpl implements MigrationService {

    private static final Logger logger = LoggerFactory.getLogger(MigrationServiceImpl.class);
    private static final int JOB_BATCH_SIZE = 100;
    private static final int PILOT_DEFAULT_LIMIT = 500;
    private static final int PILOT_MAX_LIMIT = 1_000;
    private static final int BATCH_DEFAULT_LIMIT = 10_000;
    private static final int BATCH_MAX_LIMIT = 100_000;
    private static final int MAX_MANUAL_RETRY_IDS = 1_000;
    private static final int MAX_MANUAL_BAH_FILES = 2_000;
    private static final int MAX_ATTEMPTS = 3;
    private static final long STATISTICS_CACHE_MILLIS = 15_000L;
    private static final long FOLDER_CACHE_MILLIS = 60_000L;
    private static final String FULL_CONFIRMATION = "确认全量迁移";
    private static final String READINESS_PROBE_KEY = "__mrr_migration_readiness_probe__";

    private final OssService ossService;
    private final ScanMapper scanMapper;
    private final ImageMigrationLogMapper migrationLogMapper;
    private final MigrationJobMapper migrationJobMapper;
    private final MigrationSourceResolver sourceResolver;
    private final Executor migrationTaskExecutor;
    private final CacheManager cacheManager;
    private final MigrationExecutionFence executionFence;

    private final Object[] objectWriteLocks=java.util.stream.IntStream.range(0,256).mapToObj(i->new Object()).toArray();
    private final Object statisticsCacheLock = new Object();
    private final Object folderCacheLock = new Object();
    private final Object archiveSummaryLock = new Object();
    private volatile Map<String,Object> archiveSummaryCache;
    private volatile long archiveSummaryAt;
    private final AtomicLong summaryGeneration = new AtomicLong();
    private volatile SummarySnapshot<MigrationStatisticsDTO> cachedStatistics;
    private volatile SummarySnapshot<List<Map<String, Object>>> cachedPendingFolders;

    private record SummarySnapshot<T>(T value, long loadedAt, long generation) {
        boolean usable(long now, long currentGeneration, long ttlMillis) {
            return generation == currentGeneration && now >= loadedAt && now - loadedAt < ttlMillis;
        }
    }

    public MigrationServiceImpl(OssService ossService,
                                ScanMapper scanMapper,
                                ImageMigrationLogMapper migrationLogMapper,
                                MigrationJobMapper migrationJobMapper,
                                MigrationSourceResolver sourceResolver,
                                @Qualifier("migrationTaskExecutor") Executor migrationTaskExecutor,
                                CacheManager cacheManager,
                                MigrationExecutionFence executionFence) {
        this.ossService = ossService;
        this.scanMapper = scanMapper;
        this.migrationLogMapper = migrationLogMapper;
        this.migrationJobMapper = migrationJobMapper;
        this.sourceResolver = sourceResolver;
        this.migrationTaskExecutor = migrationTaskExecutor;
        this.cacheManager = cacheManager;
        this.executionFence = Objects.requireNonNull(executionFence, "executionFence");
    }

    @org.springframework.beans.factory.annotation.Value("${app.migration.recover-on-startup:false}")
    private boolean recoverOnStartup;

    @org.springframework.beans.factory.annotation.Value("${app.migration.auto.max-images-per-second:0}")
    private int automaticMaxImagesPerSecond;
    @org.springframework.beans.factory.annotation.Value("${app.migration.auto.image-concurrency:1}")
    private int automaticImageConcurrency=1;
    @org.springframework.beans.factory.annotation.Value("${app.migration.auto.conditional-write-verified:false}")
    private boolean conditionalWriteVerified;
    @org.springframework.beans.factory.annotation.Value("${app.migration.auto.verified-target:}")
    private String verifiedTarget="";
    @org.springframework.beans.factory.annotation.Value("${app.migration.auto.verified-generation:-1}")
    private long verifiedGeneration=-1;
    @org.springframework.beans.factory.annotation.Value("${app.migration.max-source-bytes:134217728}")
    private long maxSourceBytes=134217728L;
    @org.springframework.beans.factory.annotation.Value("${app.migration.auto.temp-budget-bytes:536870912}")
    private long autoTempBudgetBytes=536870912L;

    // Operator attestation is required in addition to the active conditional-write configuration.
    // A probe report from a different bucket is not proof of production atomicity.
    private int effectiveImageConcurrency(){
        int requested=Math.max(1,Math.min(4,automaticImageConcurrency));
        if(requested==1||!conditionalWriteVerified||capabilityProbe==null)return 1;
        var settings=capabilityProbe.settings();
        if(!settings.configured()||!settings.conditionalCreate()||!capabilityProbe.matchesVerifiedTarget(verifiedTarget,verifiedGeneration)||maxSourceBytes<=0||autoTempBudgetBytes<maxSourceBytes)return 1;
        return (int)Math.max(1,Math.min(requested,autoTempBudgetBytes/maxSourceBytes));
    }

    private boolean hasParallelDiskHeadroom(int workers){
        if(workers<=1)return true;
        try{
            // A conservative admission check; per-file limit is the hard bound on live temporary bytes.
            var tmp=java.nio.file.Path.of(System.getProperty("java.io.tmpdir"));
            long usable=java.nio.file.Files.getFileStore(tmp).getUsableSpace();
            return usable>=268435456L && maxSourceBytes <= (usable-268435456L)/workers;
        }catch(java.io.IOException|RuntimeException unavailable){return false;}
    }

    private static final int AUTO_MAX_RETRY_ROUNDS=3;
    private static final long AUTO_MAX_RETRY_WAIT_MILLIS=180_000L;
    @org.springframework.beans.factory.annotation.Autowired
    private MigrationMaintenanceRecovery maintenanceRecovery;
    @org.springframework.beans.factory.annotation.Autowired
    private com.zjcxph.imgapi.service.OssCapabilityProbe capabilityProbe;

    private MigrationExecutionFence.Lease acquireFence(String operation){
        var lease=executionFence.acquire(operation);
        if(lease==null)throw new MigrationExecutionFence.Unavailable();
        return lease;
    }
    private static void checkFence(MigrationExecutionFence.Lease lease){lease.check();}
    private static void closeFence(MigrationExecutionFence.Lease lease){lease.close();}
    private static void closeAdmission(MigrationExecutionFence.Lease lease){lease.closeIfNotDispatched();}

    @PostConstruct
    public void recoverInterruptedMigrationState() {
        if(!recoverOnStartup){
            logger.info("Global migration recovery disabled; requires confirmed single-instance maintenance");
            return;
        }
        try {
            var recovered=maintenanceRecovery.recoverExclusive();
            int interruptedJobs=recovered.jobs(),releasedScans=recovered.scans();
            if (interruptedJobs > 0 || releasedScans > 0) {
                logger.warn("Recovered OSS migration state after restart: jobs={}, scans={}",
                        interruptedJobs, releasedScans);
                invalidateSummaryCaches();
            }
        } catch (Exception exception) {
            logger.warn("Exclusive migration recovery refused: type={}",exception.getClass().getSimpleName());
        }
    }

    @Override
    public OssUploadResult uploadSingleScan(Integer scanId) {
        try(var lease=acquireFence("manual")) {
            checkFence(lease);
            assertManualUploadAllowed();
            Scan scan = scanMapper.findById(scanId);
            if (scan == null) {
                return new OssUploadResult(scanId, "failed", "扫描记录不存在: " + scanId);
            }
            OssUploadResult result = uploadLoadedScanInternal(scanId,scan,true,null,lease);
            invalidateSummaryCaches();
            return result;
        }
    }

    @Override
    public OssUploadResult uploadLoadedScan(Scan scan) {
        try(var lease=acquireFence("manual")) {
            checkFence(lease);
            assertManualUploadAllowed();
            if (scan == null || scan.getId() == null) {
                return new OssUploadResult(null, "failed", "扫描记录或 Scan ID 为空");
            }
            OssUploadResult result = uploadLoadedScanInternal(scan.getId(),scan,true,null,lease);
            invalidateSummaryCaches();
            return result;
        }
    }

    private OssUploadResult uploadLoadedScanForJob(Scan scan,MigrationExecutionFence.Lease lease) {
        if (scan == null || scan.getId() == null) {
            return new OssUploadResult(null, "failed", "扫描记录或 Scan ID 为空");
        }
        return uploadLoadedScanInternal(scan.getId(),scan,false,null,lease);
    }

    private OssUploadResult uploadLoadedScanInternal(Integer scanId,Scan scan,boolean includeSignedUrl,MigrationStageMetrics metrics,MigrationExecutionFence.Lease lease) {
        checkFence(lease);
        if (scan.getOssUrl() != null && !scan.getOssUrl().isBlank()) {
            return skippedResult(scanId, scan.getOssUrl(), "已迁移过");
        }

        if (!OssMigrationRoutePolicy.hasValidSjh(scan)) {
            return waitForSjh(scanId, scan);
        }

        String claimId=java.util.UUID.randomUUID().toString();
        long phaseStart=System.nanoTime();
        int claimed;
        try{claimed=scanMapper.markMigrationStarted(scan,claimId);}
        finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(phaseStart);}
        if (claimed == 0) {
            long lookupStart=System.nanoTime();
            Scan latest;
            try{latest=scanMapper.findById(scanId);}
            finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(lookupStart);}
            String existingOssKey = latest == null ? null : latest.getOssUrl();
            return skippedResult(
                    scanId,
                    existingOssKey,
                    existingOssKey == null || existingOssKey.isBlank()
                            ? "记录已被其他处理流程领取，或尚未到下一次重试时间"
                            : "记录已由其他处理流程迁移完成"
            );
        }

        String ossKey=buildOssKey(scan);
        if(ossKey==null)return failPermanently(scan,claimId,sourceResolver.describe(scan),
                "INVALID_OSS_KEY","无法构建 OSS Object Key");
        int currentAttempt = (scan.getMigrationAttempts() == null ? 0 : scan.getMigrationAttempts()) + 1;
        String sourceDescription = sourceResolver.describe(scan);

        try (MigrationSourceResolver.ResolvedSource source = resolveMeasured(scan,metrics)) {
            sourceDescription = source.description();
            String sourcePath = source.path().toString();
            long localStart=System.nanoTime();
            String md5;
            long fileSize;
            try{
                md5=source.sourceMd5()!=null?source.sourceMd5():ossService.calculateMd5(sourcePath);
                fileSize=source.sourceSize()!=null?source.sourceSize():ossService.getFileSize(sourcePath);
                if(metrics!=null)metrics.sourceBytes+=Math.max(0,fileSize);
            }finally{if(metrics!=null)metrics.sourceReadNanos+=MigrationStageMetrics.elapsed(localStart);}

            synchronized(objectWriteLocks[Math.floorMod(ossKey.hashCode(),objectWriteLocks.length)]){
                checkFence(lease);
                long checkStart=System.nanoTime();
                boolean exists, matches=false;
                try{
                    exists=ossService.doesObjectExist(ossKey);
                    if(exists)matches=ossService.verifyUploadIntegrity(ossKey,md5);
                }finally{if(metrics!=null)metrics.objectCheckNanos+=MigrationStageMetrics.elapsed(checkStart);}
                checkFence(lease);
                if (exists) {
                    if (!matches) {
                        long conflictStart=System.nanoTime();
                        try{return failPermanently(scan,claimId,sourceDescription,"OBJECT_CONFLICT",
                            "OSS 已存在同名对象，但内容校验不一致");}
                        finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(conflictStart);}
                    }
                    if(metrics!=null)metrics.reusedBytes+=fileSize;
                    logger.info("OSS object already exists and matches source: scanId={}", scanId);
                } else if(metrics==null){
                    checkFence(lease);
                    ossService.uploadFile(sourcePath,ossKey,md5);
                } else {
                    checkFence(lease);
                    metrics.putRequestedBytes+=fileSize;
                    long putStart=System.nanoTime();
                    try{
                        var outcome=ossService.uploadMeasured(sourcePath,ossKey,md5);
                        if(outcome==OssService.PutOutcome.WRITTEN)metrics.putConfirmedBytes+=fileSize;
                        else if(outcome==OssService.PutOutcome.REUSED)metrics.reusedBytes+=fileSize;
                    }finally{metrics.putNanos+=MigrationStageMetrics.elapsed(putStart);}
                }
            }

            checkFence(lease);
            long databaseStart=System.nanoTime();
            try{
                int updated;
                try{
                    updated=scanMapper.completeClaimedMigration(scan,currentAttempt,claimId,ossKey,fileSize,md5);
                }catch(RuntimeException uncertain){
                    // A lost commit response is not proof of rollback. Never overwrite a terminal row.
                    try{updated=scanMapper.confirmCompletedMigration(scan,ossKey,fileSize,md5);}
                    catch(RuntimeException unavailable){updated=0;}
                    if(updated!=1){
                        logger.warn("Migration database outcome unknown: scanId={}",scanId);
                        return new OssUploadResult(scanId,"failed","迁移提交结果未知，请核对当前记录");
                    }
                    logger.info("Migration completion reconciled after uncertain commit: scanId={}",scanId);
                }
                if (updated != 1) {
                    // Keep the object for integrity-checked reconciliation; never delete a potentially shared object.
                    logger.warn("Migration object persisted but claim/source changed: scanId={}", scanId);
                    if(scanMapper.markMigrationRetryWait(scan,claimId,"MIGRATION_COMMIT_CONFLICT",Date.from(Instant.now().plusSeconds(60)))!=1)
                        scanMapper.releaseChangedMigration(scan,claimId);
                    logMigration(scanId, sourceDescription, null, "failed", "MIGRATION_COMMIT_CONFLICT", fileSize, md5);
                    return new OssUploadResult(scanId,"failed","存储对象已处理，但数据库迁移状态未确认，请复核");
                }
                invalidateScanSourceCachesAfterCommit(scanId, scan.getArchiveId());
                logMigration(scanId, sourceDescription, ossKey, "success", null, fileSize, md5);
            }finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(databaseStart);}

            OssUploadResult result = new OssUploadResult();
            result.setScanId(scanId);
            result.setFileSize(fileSize);
            result.setChecksumMd5(md5);
            result.setStatus("success");
            if (includeSignedUrl) {
                try {
                    result.setOssUrl(ossService.generatePresignedUrl(ossKey));
                } catch (Exception exception) {
                    logger.warn(
                            "Scan {} migrated successfully, but presigned URL generation failed: type={}",
                            scanId,
                            exception.getClass().getSimpleName()
                    );
                }
            }
            return result;
        } catch (MigrationExecutionFence.Unavailable lost) {
            throw lost; // Never settle a claimed image under lost execution ownership.
        } catch (MigrationSourceResolver.SourceResolutionException exception) {
            checkFence(lease);
            logger.warn("Migration source failed: scanId={}, type={}",scanId,exception.getClass().getSimpleName());
            long failureStart=System.nanoTime();
            try{
            if (exception.isPermanent()) {
                return failPermanently(
                        scan,claimId,
                        sourceDescription,
                        exception.getCause() instanceof NginxOnlyMigrationSourceResolver.SourceValidationException validation
                            ?validation.code():"SOURCE_FILE_UNAVAILABLE",
                        exception.getCause() instanceof NginxOnlyMigrationSourceResolver.SourceValidationException validation
                            ? "迁移诊断："+validation.code():"源影像不存在或不可访问"
                );
            }
            return failTemporarilyOrPermanently(
                    scan,claimId,
                    sourceDescription,
                    currentAttempt,
                    exception
            );
            }finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(failureStart);}
        } catch (Exception exception) {
            checkFence(lease);
            logger.warn("Migration upload failed: scanId={}, type={}",scanId,exception.getClass().getSimpleName());
            long failureStart=System.nanoTime();
            try{return failTemporarilyOrPermanently(scan,claimId,sourceDescription,currentAttempt,exception);}
            finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(failureStart);}
        }
    }

    private MigrationSourceResolver.ResolvedSource resolveMeasured(Scan scan,MigrationStageMetrics metrics)throws java.io.IOException{
        long started=System.nanoTime();
        try{return sourceResolver.resolve(scan);}
        finally{if(metrics!=null)metrics.sourceReadNanos+=MigrationStageMetrics.elapsed(started);}
    }

    @Override
    public List<OssUploadResult> uploadByBah(String bah) {
        try(var lease=acquireFence("manual")) {
            checkFence(lease);
            assertManualUploadAllowed();
            List<Scan> scans = scanMapper.findByBah(MedicalRecordCodeUtils.normalizeOrEmpty(bah),
                    MedicalRecordCodeUtils.toSearchTerm(bah), MAX_MANUAL_BAH_FILES + 1);
            List<OssUploadResult> results = new ArrayList<>();

            if (scans == null || scans.isEmpty()) {
                results.add(new OssUploadResult(null, "failed", "未找到该病案号的扫描记录: " + bah));
                return results;
            }
            if (scans.size() > MAX_MANUAL_BAH_FILES) {
                throw new IllegalArgumentException("该病案包含图片过多，请使用试迁移或批次迁移任务处理");
            }

            for (Scan scan : scans) {
                if (scan.getUploadFlag() == null || scan.getUploadFlag() == 0) {
                    continue;
                }
                results.add(uploadLoadedScanInternal(scan.getId(),scan,true,null,lease));
            }
            invalidateSummaryCaches();
            return results;
        }
    }

    @Override
    public MigrationStatisticsDTO getStatistics() {
        long now = System.currentTimeMillis();
        SummarySnapshot<MigrationStatisticsDTO> cached = cachedStatistics;
        if (cached != null && cached.usable(now, summaryGeneration.get(), STATISTICS_CACHE_MILLIS)) {
            return cached.value();
        }

        synchronized (statisticsCacheLock) {
            now = System.currentTimeMillis();
            cached = cachedStatistics;
            long generation = summaryGeneration.get();
            if (cached != null && cached.usable(now, generation, STATISTICS_CACHE_MILLIS)) {
                return cached.value();
            }

            Map<String, Object> counts = scanMapper.countMigrationStats();
            long total = number(counts, "total");
            long migrated = number(counts, "migrated");
            long verified = number(counts, "verified");
            long failed = number(counts, "failed");
            long retryWait = number(counts, "retry_wait");
            long migrating = number(counts, "migrating");
            long waitingSjh = number(counts, "waiting_sjh");
            long pending = number(counts, "pending");
            long migratedTotal = migrated + verified;

            MigrationStatisticsDTO statistics = new MigrationStatisticsDTO();
            statistics.setTotalCount(total);
            statistics.setMigratedCount(migratedTotal);
            statistics.setFailedCount(failed);
            statistics.setRetryWaitCount(retryWait);
            statistics.setMigratingCount(migrating);
            statistics.setWaitingSjhCount(waitingSjh);
            statistics.setPendingCount(pending);
            if (total > 0) {
                statistics.setPercentage(Math.round(migratedTotal * 10000.0 / total) / 100.0);
            }

            cachedStatistics = new SummarySnapshot<>(statistics, now, generation);
            return statistics;
        }
    }

    @Override
    public MigrationReadinessDTO getReadiness(int sampleSize) {
        int safeSampleSize = Math.max(1, Math.min(sampleSize, 200));
        MigrationStatisticsDTO statistics = getStatistics();
        MigrationReadinessDTO readiness = new MigrationReadinessDTO();
        readiness.setPendingCount(statistics.getPendingCount());
        if (statistics.getWaitingSjhCount() > 0) {
            readiness.getWarnings().add("有 " + statistics.getWaitingSjhCount()
                    + " 张图片缺少合法上架号，已保留并等待补齐，不会计入失败或重试");
        }

        MigrationJob activeJob = migrationJobMapper.findLatestActive();
        readiness.setActiveJob(activeJob);
        readiness.setNoActiveJob(activeJob == null);
        if (activeJob != null) {
            readiness.getWarnings().add("已有迁移任务正在运行，请等待完成或安全取消后再创建新任务");
        }

        var connection=capabilityProbe==null?null:capabilityProbe.readinessCheck();
        readiness.setOssConnection(connection);
        boolean ossConfigured=canSignLocally()&&(connection==null||"passed".equals(connection.status()));
        readiness.setOssConfigured(ossConfigured);
        if (!ossConfigured) {
            readiness.getWarnings().add("OSS 实际列表检测或签名配置未通过，请检查连接、凭据及受管前缀权限");
        }

        List<Scan> sample = statistics.getPendingCount() > 0
                ? getPendingMigrations(safeSampleSize)
                : List.of();
        readiness.setSampleSize(sample.size());
        for (Scan scan : sample) {
            if (sourceResolver.canRead(scan)) {
                readiness.setSampleReadableCount(readiness.getSampleReadableCount() + 1);
            } else {
                readiness.setSampleMissingCount(readiness.getSampleMissingCount() + 1);
            }
        }

        boolean localConfigured = sourceResolver.isLocalBasePathConfigured();
        boolean sourceReadable = sourceResolver.isLocalBasePathReadable()
                || readiness.getSampleReadableCount() > 0;
        readiness.setSourcePathConfigured(localConfigured || readiness.getSampleReadableCount() > 0);
        readiness.setSourcePathReadable(sourceReadable);

        if (!sourceReadable) {
            readiness.getWarnings().add("当前抽样未找到可读 Nginx 图片；请先核对图片服务器地址、路由和权限");
        }
        if (readiness.getSampleMissingCount() > 0) {
            readiness.getWarnings().add("抽样中存在 Nginx 缺失或不可读文件；404 会标记永久失败，超时和连接异常会等待重试");
        }
        if (statistics.getPendingCount() == 0) {
            readiness.getWarnings().add("当前没有待迁移记录");
        } else if (sample.isEmpty()) {
            readiness.getWarnings().add("当前只有尚未到重试时间的记录，暂时没有可领取的迁移数据");
        }

        readiness.setReady(
                ossConfigured
                        && activeJob == null
                        && statistics.getPendingCount() > 0
                        && !sample.isEmpty()
        );
        if (statistics.getMigratedCount() == 0) {
            readiness.setRecommendedMode("pilot");
            readiness.setRecommendedAction("先迁移 100 至 500 张真实图片，核对访问、下载与日志后再扩大批次");
        } else {
            readiness.setRecommendedMode("batch");
            readiness.setRecommendedAction("继续使用限定数量的批次迁移，稳定后再人工确认全量迁移");
        }
        return readiness;
    }

    @Override
    public List<Scan> getPendingMigrations(int limit) {
        return scanMapper.findPendingMigration(safePendingLimit(limit));
    }

    @Override
    public List<Scan> getPendingMigrations(int limit, String folder) {
        int safeLimit = safePendingLimit(limit);
        if (folder != null && !folder.isBlank()) {
            return scanMapper.findPendingByFolder(folder.trim(), safeLimit);
        }
        return getPendingMigrations(safeLimit);
    }

    @Override
    public List<Map<String, Object>> getPendingFolders() {
        long now = System.currentTimeMillis();
        SummarySnapshot<List<Map<String, Object>>> cached = cachedPendingFolders;
        if (cached != null && cached.usable(now, summaryGeneration.get(), FOLDER_CACHE_MILLIS)) {
            return cached.value();
        }
        synchronized (folderCacheLock) {
            now = System.currentTimeMillis();
            cached = cachedPendingFolders;
            long generation = summaryGeneration.get();
            if (cached != null && cached.usable(now, generation, FOLDER_CACHE_MILLIS)) {
                return cached.value();
            }
            List<Map<String, Object>> folders = scanMapper.findPendingFolders();
            List<Map<String, Object>> result = folders == null ? List.of() : List.copyOf(folders);
            cachedPendingFolders = new SummarySnapshot<>(result, now, generation);
            return result;
        }
    }

    @Override
    public String getOssSignedUrl(Integer scanId) {
        if (scanId == null || scanId <= 0) return null;
        Scan scan = scanMapper.findActiveByIds(List.of(scanId)).stream().findFirst().orElse(null);
        if (scan == null || scan.getOssUrl() == null || scan.getOssUrl().isBlank()) {
            return null;
        }
        return ossService.generatePresignedUrl(scan.getOssUrl());
    }

    @Override
    public List<ImageMigrationLog> getMigrationLogs(String status, int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return migrationLogMapper.findWithPagination(status, offset, size);
    }

    @Override
    public long countMigrationLogs(String status) {
        return migrationLogMapper.countWithFilter(status);
    }

    @Override
    public void enrichWithPresignedUrl(ImageMigrationLog log) {
        if (log == null) return;
        String historicalKey = log.getOssUrl();
        log.setOssUrl(null);
        if (!"success".equals(log.getMigrationStatus()) || historicalKey == null || historicalKey.isBlank()
                || log.getScanId() == null || log.getScanId() <= 0) return;
        try {
            Scan current=scanMapper.findActiveByIds(List.of(log.getScanId())).stream().findFirst().orElse(null);
            if(current!=null && historicalKey.equals(current.getOssUrl()))
                log.setOssUrl(ossService.generatePresignedUrl(historicalKey));
        } catch(Exception exception) {
            logger.warn("Migration log preview unavailable: logId={}, type={}",log.getId(),exception.getClass().getSimpleName());
        }
    }

    @Override
    public MigrationJob createMigrationJob(MigrationJobRequest request) {
        MigrationJob active = migrationJobMapper.findLatestActive();
        if (active != null) {
            active.setReused(true);
            return active;
        }

        var lease=acquireFence("job");
        try{
            checkFence(lease);
            return createMigrationJobOwned(request,lease);
        }finally{closeAdmission(lease);}
    }

    private MigrationJob createMigrationJobOwned(MigrationJobRequest request,MigrationExecutionFence.Lease lease){
        var active=migrationJobMapper.findLatestActive();
        if(active!=null){active.setReused(true);return active;}
        if(migrationJobMapper.hasUnsettledImageClaims())
            throw new IllegalStateException("存在未确认图片领取，请先完成离线恢复");
        String mode = normalizeMode(request == null ? null : request.getMode());
        String folder = normalizeFolder(request == null ? null : request.getFolder());
        String unit = request == null ? null : trimToNull(request.getMigrationUnit());
        if ("auto".equals(mode)) {
            if (request == null || !"archive".equals(unit) || folder != null || request.getLimit()!=null
                    || trimToNull(request.getMinSjh())!=null || trimToNull(request.getMaxSjh())!=null)
                throw new IllegalArgumentException("自动迁移不接受手工批次、目录或范围限制");
            return createAutomaticJob(lease);
        }
        if ("archive".equals(unit)) {
            return createArchiveMigrationJob(request, mode, folder,lease);
        }
        if (unit != null && !"scan".equals(unit)) throw new IllegalArgumentException("不支持的迁移单位");
        if (request != null && (trimToNull(request.getMinSjh()) != null || trimToNull(request.getMaxSjh()) != null))
            throw new IllegalArgumentException("上架号范围仅支持逐本迁移");
        long requestedCount = resolveRequestedCount(
                mode,
                request == null ? null : request.getLimit(),
                request == null ? null : request.getConfirmation()
        );
        assertMigrationCanStart(mode, folder);

        Integer maxScanId = scanMapper.findMaxPendingMigrationId(folder);
        if (maxScanId == null) {
            return null;
        }

        long totalCount;
        long persistedRequestedCount;
        if ("full".equals(mode)) {
            long eligibleCount = scanMapper.countEligibleMigrations(maxScanId, folder);
            if (eligibleCount <= 0) {
                return null;
            }
            totalCount = eligibleCount;
            persistedRequestedCount = eligibleCount;
        } else {
            totalCount = requestedCount;
            persistedRequestedCount = requestedCount;
        }

        MigrationJob job = new MigrationJob();
        job.setStatus("pending");
        job.setMode(mode);
        job.setScopeValue(folder);
        job.setRequestedCount(persistedRequestedCount);
        job.setMaxScanId(maxScanId);
        job.setCancelRequested(false);
        job.setTotalCount(totalCount);
        job.setProcessedCount(0L);
        job.setFailedCount(0L);
        job.setRate(BigDecimal.ZERO);
        job.setCreatedBy(AuthContext.getCurrentUser() != null
                ? AuthContext.getCurrentUser().getUsername()
                : "system");

        try {
            checkFence(lease);migrationJobMapper.insert(job);
        } catch (DataIntegrityViolationException exception) {
            MigrationJob existing = migrationJobMapper.findLatestActive();
            if (existing != null) {
                existing.setReused(true);
                return existing;
            }
            throw exception;
        }

        executeMigrationJobAsync(job.getId(),lease);
        return job;
    }

    private MigrationJob createArchiveMigrationJob(MigrationJobRequest request,String mode,String folder,MigrationExecutionFence.Lease lease) {
        if (!"batch".equals(mode) || folder != null)
            throw new IllegalArgumentException("逐本迁移仅支持限定批次，不按图片目录拆分病案");
        int limit = (int) normalizeLimit(request.getLimit(), 100, 1000);
        String min = normalizeArchiveBound(request.getMinSjh());
        String max = normalizeArchiveBound(request.getMaxSjh());
        if (min != null && max != null && new java.math.BigInteger(min).compareTo(new java.math.BigInteger(max)) > 0)
            throw new IllegalArgumentException("最小上架号不能大于最大上架号");
        if (!canCreatePresignedUrl()) throw new IllegalStateException("OSS 尚未完成配置");
        Integer snapshot = scanMapper.findMigrationSnapshotMaxId();
        if (snapshot == null) return null;
        List<String> plan = scanMapper.findArchiveMigrationPlan(snapshot, min, max, limit);
        if (plan.isEmpty()) return null;
        String[] first = plan.getFirst().split(":", 2);
        long firstId = Long.parseLong(first[0]);
        String sjh = first[1];
        List<Scan> sample = scanMapper.findPendingMigrationInArchive(firstId, sjh, 0, snapshot, 20);
        if (sample.isEmpty() || !(sourceResolver.isLocalBasePathReadable() || sample.stream().anyMatch(sourceResolver::canRead)))
            throw new IllegalStateException("首本病案抽样未找到可读图片，请先检查 Nginx 来源");
        MigrationJob job = new MigrationJob();
        job.setStatus("pending"); job.setMode("batch"); job.setMigrationUnit("archive");
        job.setArchivePlan(String.join(",", plan));
        job.setMinSjh(min); job.setMaxSjh(max);
        job.setRequestedCount((long) limit); job.setTotalCount((long) plan.size());
        job.setMaxScanId(snapshot); job.setCancelRequested(false);
        job.setProcessedCount(0L); job.setFailedCount(0L); job.setRate(BigDecimal.ZERO);
        job.setProcessedImages(0L); job.setFailedImages(0L);
        job.setCreatedBy(AuthContext.getCurrentUser() != null ? AuthContext.getCurrentUser().getUsername() : "system");
        try {
            checkFence(lease);migrationJobMapper.insert(job);
        } catch (DataIntegrityViolationException conflict) {
            MigrationJob existing = migrationJobMapper.findLatestActive();
            if (existing != null) { existing.setReused(true); return existing; }
            throw conflict;
        }
        executeMigrationJobAsync(job.getId(),lease);
        return job;
    }

    private MigrationJob createAutomaticJob(MigrationExecutionFence.Lease lease) {
        if (migrationJobMapper.hasUnsettledImageClaims()) throw new IllegalStateException("存在未确认的图片领取，请先完成离线恢复");
        if (!canCreatePresignedUrl()) throw new IllegalStateException("OSS 尚未完成配置");
        Integer snapshot = scanMapper.findMigrationSnapshotMaxId();
        if (snapshot == null) return null;
        var samplePlan = scanMapper.findArchiveMigrationPlan(snapshot,null,null,3);
        if (samplePlan.isEmpty()) return null;
        boolean readable = sourceResolver.isLocalBasePathReadable();
        if (!readable) {
            for(String entry:samplePlan) {
                String[] key=entry.split(":",2);
                if(scanMapper.findPendingMigrationInArchive(Long.parseLong(key[0]),key[1],0,snapshot,5)
                    .stream().anyMatch(sourceResolver::canRead)) { readable=true; break; }
            }
        }
        if (!readable) throw new IllegalStateException("上架号靠前的病案抽样不可读，请先检查 Nginx 图片源");
        MigrationJob job=new MigrationJob();
        job.setStatus("pending");job.setMode("auto");job.setMigrationUnit("archive");
        job.setMaxScanId(snapshot);job.setCancelRequested(false);job.setPauseRequested(false);
        // No full-table count: total is unknown until the automatic session is exhausted.
        job.setTotalCount(0L);job.setProcessedCount(0L);job.setFailedCount(0L);
        job.setProcessedImages(0L);job.setFailedImages(0L);
        job.setMaxImagesPerSecond(Math.max(0,Math.min(100,automaticMaxImagesPerSecond)));job.setRate(BigDecimal.ZERO);
        job.setCreatedBy(AuthContext.getCurrentUser()!=null?AuthContext.getCurrentUser().getUsername():"system");
        try { checkFence(lease);migrationJobMapper.insert(job); }
        catch(DataIntegrityViolationException conflict) {
            var active=migrationJobMapper.findLatestActive();
            if(active!=null){active.setReused(true);return active;}
            throw conflict;
        }
        executeMigrationJobAsync(job.getId(),lease);
        return job;
    }

    @Override
    public MigrationJob pauseMigrationJob(Long id) {
        if(migrationJobMapper.requestPause(id)!=1) throw new IllegalStateException("仅运行中的自动任务可以暂停");
        return migrationJobMapper.findById(id);
    }

    @Override
    public MigrationJob resumeMigrationJob(Long id) {
        var lease=acquireFence("job");
        try{
            checkFence(lease);
            if(!canCreatePresignedUrl()) throw new IllegalStateException("请先检查 OSS 配置");
            if(migrationJobMapper.hasUnsettledImageClaims())
                throw new IllegalStateException("存在未确认的图片领取，请先确认执行器已停止并完成离线恢复");
            checkFence(lease);
            if(migrationJobMapper.resumeAuto(id)!=1) throw new IllegalStateException("仅已安全暂停的自动任务可以继续");
            try {
                lease.dispatched();
                migrationTaskExecutor.execute(() -> runMigrationJobOwned(id,lease));
            } catch(RejectedExecutionException ex) {
                try{migrationJobMapper.restorePaused(id);}
                finally{closeFence(lease);}
                throw new IllegalStateException("执行器暂不可用，任务仍保留暂停状态",ex);
            }
            return migrationJobMapper.findById(id);
        }finally{closeAdmission(lease);}
    }

    @Override
    public PageResult<MigrationArchiveRecord> listArchiveHistory(String status,String code,int page,int size) {
        String state=trimToNull(status), query=trimToNull(code);
        if(state!=null&&!Set.of("running","paused","completed","partial","failed","cancelled","interrupted").contains(state))
            throw new IllegalArgumentException("无效的病案迁移状态");
        if(query!=null&&query.length()>64)throw new IllegalArgumentException("编号过长");
        int offset=PaginationUtils.calculateOffset(page,size);
        return PageResult.of(migrationJobMapper.listBooks(state,query,size,offset),migrationJobMapper.countBooks(state,query),page,size);
    }

    @Override
    public Map<String,Object> archiveHistorySummary() {
        synchronized(archiveSummaryLock){
            long now=System.currentTimeMillis();
            if(archiveSummaryCache!=null&&now-archiveSummaryAt>=0&&now-archiveSummaryAt<15_000)
                return archiveSummaryCache;
            Map<String,Object> result=new java.util.HashMap<>(migrationJobMapper.bookSummary());
            result.put("daily",migrationJobMapper.completedBookTrend());
            archiveSummaryCache=Map.copyOf(result);archiveSummaryAt=now;
            return archiveSummaryCache;
        }
    }

    @Override
    public List<Map<String,Object>> nextArchiveCandidates() {
        var job=migrationJobMapper.findLatestActive();
        Integer snapshot=job!=null?job.getMaxScanId():scanMapper.findMigrationSnapshotMaxId();
        if(snapshot==null||(job!=null&&!"auto".equals(job.getMode())))return List.of();
        List<String> plan;
        if(job==null)plan=scanMapper.findArchiveMigrationPlan(snapshot,null,null,5);
        else{
            if(job.getNextRetryAt()!=null&&job.getNextRetryAt().after(new Date()))return List.of();
            int round=job.getRetryRound()==null?0:job.getRetryRound();
            var last=migrationJobMapper.latestBookInRound(job.getId(),round);
            plan=scanMapper.findAutomaticArchivePlan(job.getId(),snapshot,round,last==null?null:last.getSjh(),last==null?0:last.getArchiveId(),5);
        }
        List<Map<String,Object>> rows=new ArrayList<>();
        for(String entry:plan){
            String[] key=entry.split(":",2);long archiveId=Long.parseLong(key[0]);
            var counts=scanMapper.countArchiveMigrationImages(archiveId,snapshot);
            rows.add(Map.of("sjh",key[1],"totalCount",number(counts,"total"),"migratedCount",number(counts,"migrated")));
        }
        return rows;
    }

    @Override
    public Map<String,Object> archiveUnmigratedImages(long recordId,int afterId,int limit){
        var book=migrationJobMapper.findBook(recordId);
        if(book==null)throw new IllegalArgumentException("病案迁移记录不存在");
        var job=migrationJobMapper.findById(book.getJobId());
        if(job==null||job.getMaxScanId()==null)throw new IllegalStateException("迁移快照不可用");
        int size=Math.max(1,Math.min(limit,100));
        var scans=scanMapper.findUnmigratedBookImages(book.getArchiveId(),job.getMaxScanId(),Math.max(0,afterId),size+1);
        boolean more=scans.size()>size;
        List<Map<String,Object>> rows=new ArrayList<>();
        for(Scan scan:scans.subList(0,Math.min(size,scans.size()))){
            var safe=com.zjcxph.imgapi.utils.MigrationLogPrivacy.migrationRecord(scan);
            Map<String,Object> row=new java.util.HashMap<>();
            row.put("scanId",safe.getId());row.put("status",safe.getMigrationStatus());
            row.put("errorCode",safe.getMigrationErrorCode());row.put("attempts",safe.getMigrationAttempts());
            row.put("nextRetryAt",safe.getMigrationNextRetryAt());rows.add(row);
        }
        return Map.of("list",rows,"hasMore",more,"nextAfterId",rows.isEmpty()?Math.max(0,afterId):rows.getLast().get("scanId"));
    }

    private String normalizeArchiveBound(String value) {
        String normalized = trimToNull(value);
        if (normalized != null && !normalized.matches("[0-9]{1,64}"))
            throw new IllegalArgumentException("上架号范围必须为 1 至 64 位数字");
        return normalized;
    }

    @Override
    public MigrationJob getMigrationJob(Long id) {
        return migrationJobMapper.findById(id);
    }

    @Override
    public PageResult<MigrationJob> listMigrationJobs(int page, int size) {
        int offset = PaginationUtils.calculateOffset(page, size);
        List<MigrationJob> jobs = migrationJobMapper.findAllPaginated(offset, size);
        int total = migrationJobMapper.countAll();
        return PageResult.of(jobs, total, page, size);
    }

    @Override
    public MigrationJob cancelMigrationJob(Long id) {
        MigrationJob job = migrationJobMapper.findById(id);
        if (job == null) {
            return null;
        }
        if ("auto".equals(job.getMode())) migrationJobMapper.requestAutoStop(id);
        else migrationJobMapper.requestCancel(id);
        return migrationJobMapper.findById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int retryFailedScans(List<Integer> scanIds) {
        var lease=acquireFence("reset");
        boolean deferred=false;
        try{
            checkFence(lease);
            if(TransactionSynchronizationManager.isSynchronizationActive()){
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                    @Override public void afterCompletion(int status){closeFence(lease);}
                });
                deferred=true;
            }
            return retryFailedScansOwned(scanIds);
        }finally{if(!deferred)closeFence(lease);}
    }

    private int retryFailedScansOwned(List<Integer> scanIds){
        if(migrationJobMapper.hasUnsettledImageClaims())
            throw new IllegalStateException("存在未确认的图片领取，请先完成离线恢复");
        if (hasActiveMigrationJob()) {
            throw new IllegalStateException("迁移任务运行期间不能重置失败记录");
        }
        if (scanIds == null || scanIds.isEmpty()) {
            throw new IllegalArgumentException("scanIds 不能为空");
        }
        Set<Integer> uniqueIds = new LinkedHashSet<>(scanIds);
        uniqueIds.remove(null);
        if (uniqueIds.isEmpty()) {
            throw new IllegalArgumentException("scanIds 不能为空");
        }
        if (uniqueIds.size() > MAX_MANUAL_RETRY_IDS) {
            throw new IllegalArgumentException("单次最多重置 " + MAX_MANUAL_RETRY_IDS + " 条记录");
        }
        int updated = scanMapper.resetMigrationFailures(new ArrayList<>(uniqueIds));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidateSummaryCaches();
                }
            });
        } else {
            invalidateSummaryCaches();
        }
        return updated;
    }

    @Override
    public boolean hasActiveMigrationJob() {
        return migrationJobMapper.findLatestActive() != null;
    }

    private void executeMigrationJobAsync(Long jobId,MigrationExecutionFence.Lease lease) {
        try {
            lease.dispatched();
            migrationTaskExecutor.execute(() -> runMigrationJobOwned(jobId,lease));
        } catch (RejectedExecutionException exception) {
            logger.error("Migration executor rejected job {}", jobId, exception);
            try{migrationJobMapper.complete(
                    jobId,
                    "failed",
                    0,
                    0,
                    0,
                    BigDecimal.ZERO,
                    "迁移执行器暂不可用，任务未启动，请稍后重新创建",
                    new Date()
            );}finally{closeFence(lease);}
            invalidateSummaryCaches();
            throw new IllegalStateException("迁移执行器暂不可用，任务未启动，请稍后重试", exception);
        }
    }

    private void runMigrationJob(Long jobId) {
        runMigrationJobOwned(jobId,acquireFence("job"));
    }

    private void runMigrationJobOwned(Long jobId,MigrationExecutionFence.Lease lease){
        try{checkFence(lease);runMigrationJobInternal(jobId,lease);}
        catch(MigrationExecutionFence.Unavailable lost){logger.warn("Migration execution ownership lost; offline recovery required");}
        finally{
            // Complete JDBC fence cleanup before returning the interrupt to the executor.
            boolean interrupted=Thread.interrupted();
            try{closeFence(lease);}
            finally{if(interrupted)Thread.currentThread().interrupt();}
        }
    }

    private void runMigrationJobInternal(Long jobId,MigrationExecutionFence.Lease lease) {
        MigrationJob job = migrationJobMapper.findById(jobId);
        if (job == null) {
            logger.error("Migration job {} was not visible after creation", jobId);
            return;
        }

        long plannedTotal = job.getTotalCount() == null ? 0 : job.getTotalCount();
        long processed = 0;
        long failed = 0;
        boolean claimed = false;

        try {
            if (Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId))) {
                cancelUnstartedJob(jobId);
                return;
            }

            checkFence(lease);
            Date startedAt = new Date();
            if (migrationJobMapper.markRunning(jobId, startedAt) == 0) {
                if (Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId))) {
                    cancelUnstartedJob(jobId);
                } else {
                    logger.warn("Migration job {} could not transition from pending to running", jobId);
                }
                return;
            }

            claimed = true;
            if ("auto".equals(job.getMode())) {
                runAutomaticJob(job,lease);
                return;
            }
            if ("archive".equals(job.getMigrationUnit())) {
                runClaimedArchiveJob(job,lease);
                return;
            }
            int afterId = 0;
            boolean cancelled = false;
            boolean exhausted = false;

            while (processed < plannedTotal) {
                checkFence(lease);
                MigrationJob observed = migrationJobMapper.findById(jobId);
                if (!isExecutingJob(observed)) {
                    invalidateSummaryCaches();
                    return;
                }
                if (Boolean.TRUE.equals(observed.getCancelRequested())) {
                    cancelled = true;
                    break;
                }

                int fetchSize = (int) Math.min(JOB_BATCH_SIZE, plannedTotal - processed);
                List<Scan> batch = scanMapper.findPendingMigrationAfterId(
                        afterId,
                        job.getMaxScanId(),
                        job.getScopeValue(),
                        fetchSize
                );
                if (batch.isEmpty()) {
                    exhausted = true;
                    break;
                }

                for (Scan scan : batch) {
                    afterId = Math.max(afterId, scan.getId());
                    MigrationJob current = migrationJobMapper.findById(jobId);
                    if (!isExecutingJob(current)) {
                        invalidateSummaryCaches();
                        return;
                    }
                    if (Boolean.TRUE.equals(current.getCancelRequested())) {
                        cancelled = true;
                        break;
                    }

                    OssUploadResult result;
                    try {
                        result = uploadLoadedScanForJob(scan,lease);
                    } catch (MigrationExecutionFence.Unavailable lost){throw lost;} catch (Exception exception) {
                        logger.error("Migration failed: scanId={}, type={}",scan.getId(),exception.getClass().getSimpleName());
                        result = new OssUploadResult(
                                scan.getId(),
                                "failed",
                                safeErrorMessage(exception)
                        );
                    }
                    processed++;
                    if (!("success".equals(result.getStatus())
                            || "skipped".equals(result.getStatus())
                            || "waiting_sjh".equals(result.getStatus()))) {
                        failed++;
                    }
                }

                checkFence(lease);
                if(migrationJobMapper.updateProgress(
                        jobId,
                        processed,
                        failed,
                        calculateRate(processed, plannedTotal)
                )!=1){
                    logger.warn("Migration job no longer active: jobId={}",jobId);
                    invalidateSummaryCaches();return;
                }
                if (cancelled) {
                    break;
                }
            }

            if (!cancelled && Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId))) {
                cancelled = true;
            }

            long finalTotal = exhausted && processed > 0 && processed < plannedTotal
                    ? processed
                    : plannedTotal;
            String status;
            String errorMessage = null;
            if (cancelled) {
                status = "cancelled";
                errorMessage = "管理员已请求安全取消，未处理记录仍保持待迁移状态";
            } else if (processed == 0 && plannedTotal > 0) {
                status = "failed";
                errorMessage = "未领取到可处理记录，请刷新迁移前检查后重试";
            } else {
                status = failed > 0 ? "completed_with_errors" : "completed";
            }

            checkFence(lease);
            settleClaimedJob(jobId, status, finalTotal, processed, failed, errorMessage);
        } catch (MigrationExecutionFence.Unavailable lost){throw lost;
        } catch (Exception exception) {
            checkFence(lease);
            logger.error("Migration job error: jobId={}, type={}",jobId,exception.getClass().getSimpleName());
            if (!claimed) {
                // A rejected or uncertain claim cannot authorize terminal writes against another worker.
                invalidateSummaryCaches();
                return;
            }
            boolean cancelled = Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(jobId));
            settleClaimedJob(jobId, cancelled ? "cancelled" : "failed", plannedTotal, processed, failed,
                    cancelled ? "管理员已请求安全取消，任务异常退出后已停止" : safeErrorMessage(exception));
        }
    }

    private static long zero(Long value){return value==null?0:value;}

    /** Single coordinator with at most four image workers; seek through the archive index in bounded chunks. The
     * history record is the durable cursor, and one book is open at any time. */
    private void runAutomaticJob(MigrationJob job,MigrationExecutionFence.Lease lease) {
        long id=job.getId(), processed=zero(job.getProcessedCount()), failed=zero(job.getFailedCount());
        long jobImages=zero(job.getProcessedImages()),jobFailures=zero(job.getFailedImages());
        long activeMillis=zero(job.getActiveProcessingMs()),jobBytes=zero(job.getProcessedBytes());
        int round=job.getRetryRound()==null?0:job.getRetryRound();
        int maxRate=job.getMaxImagesPerSecond()==null?0:job.getMaxImagesPerSecond();
        long lastStart=0;
        int workers=effectiveImageConcurrency();
        java.util.concurrent.ExecutorService imagePool=workers==1?null:
            java.util.concurrent.Executors.newFixedThreadPool(workers, runnable->new Thread(runnable,"oss-migration-image"));
        var metrics=new MigrationStageMetrics(job);
        int consecutiveFaults=0;
        boolean coordinatorInterrupted=false;
        try {
            if(migrationJobMapper.setImageConcurrency(id,workers)!=1)return;
            MigrationArchiveRecord last=migrationJobMapper.latestBookInRound(id,round);
            java.util.ArrayDeque<String> candidates=new java.util.ArrayDeque<>();
            while(true) {
                checkFence(lease);
                MigrationJob observed=migrationJobMapper.findById(id);
                if(!isExecutingJob(observed))return;
                if(Boolean.TRUE.equals(observed.getCancelRequested())||Boolean.TRUE.equals(observed.getPauseRequested())){
                    migrationJobMapper.pauseAuto(id,"USER");return;
                }
                MigrationArchiveRecord book;
                if(last!=null&&"paused".equals(last.getStatus())){
                    if(migrationJobMapper.resumeBook(last.getId())!=1)continue;
                    book=last;book.setStatus("running");
                } else {
                    if(last!=null&&"running".equals(last.getStatus()))
                        throw new IllegalStateException("未确认的病案执行状态，需要离线恢复");
                    if(candidates.isEmpty()) candidates.addAll(scanMapper.findAutomaticArchivePlan(id,job.getMaxScanId(),round,
                        last==null?null:last.getSjh(),last==null?0:last.getArchiveId(),JOB_BATCH_SIZE));
                    if(candidates.isEmpty()){
                        // A pause arriving while scanning must win over normal completion.
                        checkFence(lease);
                        observed=migrationJobMapper.findById(id);
                        if(!isExecutingJob(observed))return;
                        if(Boolean.TRUE.equals(observed.getPauseRequested())||Boolean.TRUE.equals(observed.getCancelRequested())){
                            migrationJobMapper.pauseAuto(id,"USER");return;
                        }
                        Date retry=scanMapper.findNextAutomaticRetry(job.getMaxScanId());
                        long wait=retry==null?0:Math.max(0,retry.getTime()-System.currentTimeMillis());
                        if(retry!=null&&round<AUTO_MAX_RETRY_ROUNDS&&wait<=AUTO_MAX_RETRY_WAIT_MILLIS){
                            if(migrationJobMapper.waitForRetry(id,retry)!=1)continue;
                            // The one dedicated worker may wait, but checks control flags every <= 500ms.
                            long until=System.nanoTime()+wait*1_000_000L;
                            while(System.nanoTime()<until){
                                checkFence(lease);
                                observed=migrationJobMapper.findById(id);
                                if(!isExecutingJob(observed))return;
                                if(Boolean.TRUE.equals(observed.getCancelRequested())||Boolean.TRUE.equals(observed.getPauseRequested()))break;
                                try{Thread.sleep(Math.min(500L,Math.max(1L,(until-System.nanoTime())/1_000_000L)));}
                                catch(InterruptedException interrupted){
                                    // No image is in flight while waiting between retry rounds.
                                    // Keep the durable cursor and counters; cancel still wins in pauseAuto.
                                    coordinatorInterrupted=true;
                                    checkFence(lease);
                                    try{migrationJobMapper.pauseAuto(id,"INTERRUPTED");}
                                    catch(RuntimeException uncertain){logger.warn("Automatic task pause requires offline reconciliation");}
                                    return;
                                }
                            }
                            checkFence(lease);
                            if(migrationJobMapper.advanceRetryRound(id,round)!=1)continue;
                            round++;last=null;candidates.clear();
                            continue;
                        }
                        if(retry!=null&&migrationJobMapper.waitForRetry(id,retry)!=1)continue;
                        settleClaimedJob(id,failed>0||retry!=null?"completed_with_errors":"completed",processed,processed,failed,
                            retry==null?null:"仍有延迟重试记录，已达到本轮安全等待或重试上限");
                        return;
                    }
                    String[] entry=candidates.removeFirst().split(":",2);
                    long archiveId=Long.parseLong(entry[0]);String sjh=entry[1];
                    var counts=scanMapper.countArchiveMigrationImages(archiveId,job.getMaxScanId());
                    if(migrationJobMapper.beginBook(id,archiveId,sjh,number(counts,"total"),number(counts,"migrated"))!=1)continue;
                    book=migrationJobMapper.latestBookInRound(id,round);
                    if(book==null||!Objects.equals(book.getArchiveId(),archiveId)||!"running".equals(book.getStatus()))
                        throw new IllegalStateException("病案领取结果未确认");
                }
                String previous=round>0?migrationJobMapper.previousBookStatus(id,book.getArchiveId(),round):null;
                long images=book.getProcessedImages(),failures=book.getFailedImages(),bytes=book.getMigratedBytes();
                int cursor=0;String pauseReason=null;boolean stopped=false;
                // After a crash, a scan commit may have succeeded before history counters were checkpointed.
                // Recount authoritative image rows before resuming; do not invent lost attempt/byte metrics.
                var currentCounts=scanMapper.countArchiveMigrationImages(book.getArchiveId(),job.getMaxScanId());
                long total=number(currentCounts,"total"),migrated=number(currentCounts,"migrated");
                if(migrationJobMapper.updateAutoBook(id,book.getId(),total,migrated,images,failures,bytes,
                    "running",jobImages,jobFailures,processed,failed,activeMillis,jobBytes,metrics)!=1)return;
                while(Objects.equals(book.getSjh(),scanMapper.findMigrationArchiveSjh(book.getArchiveId()))) {
                    observed=migrationJobMapper.findById(id);
                    if(!isExecutingJob(observed))return;
                    if(Boolean.TRUE.equals(observed.getCancelRequested())||Boolean.TRUE.equals(observed.getPauseRequested())){
                        stopped=true;break;
                    }
                    var batch=scanMapper.findPendingMigrationInArchive(book.getArchiveId(),book.getSjh(),cursor,
                        job.getMaxScanId(),JOB_BATCH_SIZE);
                    if(batch.isEmpty())break;
                    int dirty=0;
                    long lastUpdate=System.nanoTime();
                    for(int offset=0;offset<batch.size()&&!stopped;){
                        long waveStart=System.nanoTime();
                        var pending=new java.util.ArrayList<java.util.concurrent.Future<ImageAttempt>>(workers);
                        Exception dispatchFailure=null;
                        boolean executionLost=false;
                        if(!hasParallelDiskHeadroom(workers)){
                            pauseReason="DISK_SPACE";stopped=true;break;
                        }
                        try{
                            for(int slot=0;slot<workers&&offset<batch.size();slot++){
                                checkFence(lease);
                                observed=migrationJobMapper.findById(id);
                                if(!isExecutingJob(observed)){executionLost=true;break;}
                                if(Boolean.TRUE.equals(observed.getCancelRequested())||Boolean.TRUE.equals(observed.getPauseRequested())){
                                    stopped=true;break;
                                }
                                long waited=0;
                                if(maxRate>0&&lastStart!=0){
                                    long waitStart=System.nanoTime();
                                    long permitted=lastStart+1_000_000_000L/maxRate;
                                    while(System.nanoTime()<permitted){
                                        Thread.sleep(Math.min(100L,Math.max(1L,(permitted-System.nanoTime())/1_000_000L)));
                                        checkFence(lease);
                                observed=migrationJobMapper.findById(id);
                                        if(!isExecutingJob(observed)){executionLost=true;break;}
                                        if(Boolean.TRUE.equals(observed.getCancelRequested())||Boolean.TRUE.equals(observed.getPauseRequested())){
                                            stopped=true;break;
                                        }
                                    }
                                    waited=System.nanoTime()-waitStart;
                                    if(stopped||executionLost)break;
                                }
                                // Recheck immediately before admitting another image.
                                checkFence(lease);
                                observed=migrationJobMapper.findById(id);
                                if(!isExecutingJob(observed)){executionLost=true;break;}
                                if(Boolean.TRUE.equals(observed.getCancelRequested())||Boolean.TRUE.equals(observed.getPauseRequested())){
                                    stopped=true;break;
                                }
                                if(!Objects.equals(book.getSjh(),scanMapper.findMigrationArchiveSjh(book.getArchiveId()))){
                                    // Finish the old wave, then settle the changed book as incomplete.
                                    offset=batch.size();break;
                                }
                                lastStart=System.nanoTime();
                                metrics.rateWaitNanos+=waited;
                                Scan scan=batch.get(offset++);
                                cursor=scan.getId();
                                if(imagePool==null)pending.add(java.util.concurrent.CompletableFuture.completedFuture(processImage(scan,lease)));
                                else pending.add(imagePool.submit(()->processImage(scan,lease)));
                            }
                        }catch(Exception error){dispatchFailure=error;}
                        // Never publish paused/failed/completed or return while a submitted image can still write.
                        var drained=drainImages(pending);
                        checkFence(lease);
                        activeMillis+=pending.isEmpty()?0:Math.max(1,(System.nanoTime()-waveStart)/1_000_000L);
                        if(executionLost)return;
                        for(ImageAttempt attempt:drained.results()){
                            metrics.merge(attempt.metrics());
                            if(attempt.error()!=null){
                                pauseReason=strongerPause(pauseReason,"UNCERTAIN_WRITE");
                                continue;
                            }
                            Scan scan=attempt.scan();
                            OssUploadResult result=attempt.result();
                            images++;jobImages++;dirty++;
                            boolean success="success".equals(result.getStatus());
                            boolean already="skipped".equals(result.getStatus())&&trimToNull(result.getOssUrl())!=null;
                            if(success||already){
                                consecutiveFaults=0;
                                migrated=Math.min(total,migrated+1);
                                if(success){long count=zero(result.getFileSize());bytes+=count;jobBytes+=count;}
                            }else{
                                failures++;jobFailures++;
                                Scan latest=scanMapper.findById(scan.getId());
                                String code=latest==null?null:latest.getMigrationErrorCode();
                                if(latest==null||"migrating".equals(latest.getMigrationStatus())||code==null)pauseReason=strongerPause(pauseReason,"UNCERTAIN_WRITE");
                                else if("SOURCE_OR_OSS_PERMISSION".equals(code))pauseReason=strongerPause(pauseReason,"PERMISSION");
                                else if("LOCAL_TEMP_UNSAFE".equals(code))pauseReason=strongerPause(pauseReason,"TEMP_UNSAFE");
                                else if("LOCAL_DISK_SPACE".equals(code))pauseReason=strongerPause(pauseReason,"DISK_SPACE");
                                else if("OSS_STORED_INTEGRITY".equals(code))pauseReason=strongerPause(pauseReason,"STORED_INTEGRITY");
                                else if("OSS_CONDITIONAL_WRITE_REJECTED".equals(code))pauseReason=strongerPause(pauseReason,"CONDITIONAL_WRITE_REJECTED");
                                else if(code.startsWith("SOURCE_OR_OSS_")||Set.of("SOURCE_EMPTY","SOURCE_LENGTH_MISMATCH","SOURCE_FORMAT_MISMATCH").contains(code)){
                                    if(++consecutiveFaults>=5)pauseReason=strongerPause(pauseReason,"REPEATED_IO");
                                }
                                else consecutiveFaults=0;
                            }
                        }
                        if(dispatchFailure!=null||drained.interrupted()||drained.unconfirmed()){
                            pauseReason=strongerPause(pauseReason,"UNCERTAIN_WRITE");stopped=true;
                        }
                        if(dirty>=10||pauseReason!=null||System.nanoTime()-lastUpdate>=2_000_000_000L){
                            if(migrationJobMapper.updateAutoBook(id,book.getId(),total,migrated,images,failures,bytes,
                                "running",jobImages,jobFailures,processed,failed,activeMillis,jobBytes,metrics)!=1)return;
                            dirty=0;lastUpdate=System.nanoTime();
                        }
                        if(pauseReason!=null)stopped=true;
                        if(drained.interrupted()||dispatchFailure instanceof InterruptedException){
                            // Restore the flag only after durable safe pause below, not before JDBC calls.
                            coordinatorInterrupted=true;
                        }
                    }
                    var counts=scanMapper.countArchiveMigrationImages(book.getArchiveId(),job.getMaxScanId());
                    total=number(counts,"total");migrated=number(counts,"migrated");
                    if(migrationJobMapper.updateAutoBook(id,book.getId(),total,migrated,images,failures,bytes,
                        "running",jobImages,jobFailures,processed,failed,activeMillis,jobBytes,metrics)!=1)return;
                    if(stopped)break;
                }
                checkFence(lease);
                observed=migrationJobMapper.findById(id);
                if(!isExecutingJob(observed))return;
                if(stopped||Boolean.TRUE.equals(observed.getCancelRequested())||Boolean.TRUE.equals(observed.getPauseRequested())){
                    migrationJobMapper.pauseAuto(id,pauseReason==null?"USER":pauseReason);return;
                }
                var counts=scanMapper.countArchiveMigrationImages(book.getArchiveId(),job.getMaxScanId());
                total=number(counts,"total");migrated=number(counts,"migrated");
                boolean complete=total>0&&migrated==total&&Objects.equals(book.getSjh(),scanMapper.findMigrationArchiveSjh(book.getArchiveId()));
                // Retry attempts add a new immutable history row, not a duplicate distinct-book count.
                if(previous==null){processed++;if(!complete)failed++;}
                else if("completed".equals(previous)&&!complete)failed++;
                else if(!"completed".equals(previous)&&complete)failed=Math.max(0,failed-1);
                String state=complete?"completed":migrated>0?"partial":"failed";
                if(migrationJobMapper.updateAutoBook(id,book.getId(),total,migrated,images,failures,bytes,state,
                    jobImages,jobFailures,processed,failed,activeMillis,jobBytes,metrics)!=1)return;
                last=migrationJobMapper.latestBookInRound(id,round);
            }
        }catch(MigrationExecutionFence.Unavailable lost){throw lost;
        }catch(Exception error){
            checkFence(lease);
            if(error instanceof InterruptedException)Thread.currentThread().interrupt();
            logger.error("Automatic migration stopped: jobId={},type={}",id,error.getClass().getSimpleName());
            // Do not release an uncertain image claim; use the existing offline recovery fence.
            try{migrationJobMapper.failAutomaticJob(id);}catch(RuntimeException ignored){logger.warn("Automatic task outcome requires offline reconciliation");}
        }finally{
            if(imagePool!=null){
                // Also drain on exceptional coordinator exit (e.g. an Error while dispatching).
                // Closing the execution lease before a worker exits would permit another writer.
                imagePool.shutdown();
                while(!imagePool.isTerminated()){
                    try{imagePool.awaitTermination(1,java.util.concurrent.TimeUnit.SECONDS);}
                    catch(InterruptedException ignored){coordinatorInterrupted=true;}
                }
            }
            if(coordinatorInterrupted)Thread.currentThread().interrupt();
            archiveSummaryCache=null;invalidateSummaryCaches();
        }
    }

    private record ImageAttempt(Scan scan,OssUploadResult result,MigrationStageMetrics metrics,Exception error){}
    private record DrainedImages(List<ImageAttempt> results,boolean interrupted,boolean unconfirmed){}

    private ImageAttempt processImage(Scan scan,MigrationExecutionFence.Lease lease){
        var delta=new MigrationStageMetrics();
        try{
            var result=uploadLoadedScanInternal(scan.getId(),scan,false,delta,lease);
            delta.observedAttempts++;
            return new ImageAttempt(scan,result,delta,null);
        }catch(Exception error){return new ImageAttempt(scan,null,delta,error);}
    }

    /** Drain without cancel(true): an interrupted Future is not evidence that its remote PUT ended. */
    private static DrainedImages drainImages(List<java.util.concurrent.Future<ImageAttempt>> pending){
        var results=new ArrayList<ImageAttempt>();
        boolean interrupted=false,unconfirmed=false;
        for(var future:pending){
            for(;;){
                try{results.add(future.get());break;}
                catch(InterruptedException ignored){interrupted=true;}
                catch(java.util.concurrent.ExecutionException error){unconfirmed=true;break;}
            }
        }
        return new DrainedImages(results,interrupted,unconfirmed);
    }

    private static String strongerPause(String existing,String next){
        if("UNCERTAIN_WRITE".equals(existing)||"UNCERTAIN_WRITE".equals(next))return "UNCERTAIN_WRITE";
        if(existing==null||"REPEATED_IO".equals(existing))return next;
        return existing;
    }

    /** Each planned archive is visited once; only individual image writes are committed.
     * The complete count is based on actual durable image references, not attempts. */
    private void runClaimedArchiveJob(MigrationJob job,MigrationExecutionFence.Lease lease) {
        long id = job.getId(), total = job.getTotalCount(), processed = 0, failed = 0;
        long processedImages = 0, failedImages = 0;
        String currentSjh = null;
        long imageTotal = 0, imageMigrated = 0;
        try {
            boolean cancelled = false;
            String[] plan = job.getArchivePlan().split(",");
            if (plan.length != total || plan.length > 1000) throw new IllegalStateException("逐本迁移计划无效");
            for (String entry : plan) {
                checkFence(lease);
                MigrationJob observed = migrationJobMapper.findById(id);
                if (!isExecutingJob(observed)) return;
                if (Boolean.TRUE.equals(observed.getCancelRequested())) { cancelled = true; break; }
                String[] planned = entry.split(":", 2);
                long archiveId = Long.parseLong(planned[0]);
                currentSjh = planned[1];
                Map<String,Object> counts = scanMapper.countArchiveMigrationImages(archiveId, job.getMaxScanId());
                imageTotal = number(counts, "total"); imageMigrated = number(counts, "migrated");
                if (migrationJobMapper.updateArchiveProgress(id, processed, failed, calculateRate(processed,total),
                        currentSjh, imageTotal, imageMigrated, processedImages, failedImages) != 1) return;
                int cursor = 0;
                if (currentSjh.trim().matches("[0-9]{4,64}") && Objects.equals(currentSjh, scanMapper.findMigrationArchiveSjh(archiveId))) {
                    while (true) {
                        observed = migrationJobMapper.findById(id);
                        if (!isExecutingJob(observed)) return;
                        if (Boolean.TRUE.equals(observed.getCancelRequested())) { cancelled = true; break; }
                        List<Scan> batch = scanMapper.findPendingMigrationInArchive(archiveId, currentSjh, cursor,
                                job.getMaxScanId(), JOB_BATCH_SIZE);
                        if (batch.isEmpty()) break;
                        for (Scan scan : batch) {
                            observed = migrationJobMapper.findById(id);
                            if (!isExecutingJob(observed)) return;
                            if (Boolean.TRUE.equals(observed.getCancelRequested())) { cancelled = true; break; }
                            cursor = scan.getId();
                            try {
                                var result = uploadLoadedScanForJob(scan,lease);
                                if (!"success".equals(result.getStatus()) && !("skipped".equals(result.getStatus()) && result.getOssUrl() != null && !result.getOssUrl().isBlank())) failedImages++;
                            } catch (MigrationExecutionFence.Unavailable lost){throw lost;} catch (Exception error) {
                                failedImages++;
                                logger.warn("Archive migration image failed: scanId={}, type={}", scan.getId(), error.getClass().getSimpleName());
                            }
                            processedImages++;
                        }
                        checkFence(lease);
                        counts = scanMapper.countArchiveMigrationImages(archiveId, job.getMaxScanId());
                        imageTotal = number(counts,"total"); imageMigrated = number(counts,"migrated");
                        if (migrationJobMapper.updateArchiveProgress(id, processed, failed, calculateRate(processed,total),
                                currentSjh, imageTotal, imageMigrated, processedImages, failedImages) != 1) return;
                        if (cancelled) break;
                    }
                }
                if (cancelled) break;
                counts = scanMapper.countArchiveMigrationImages(archiveId, job.getMaxScanId());
                imageTotal = number(counts,"total"); imageMigrated = number(counts,"migrated");
                // Empty/deleted archives and partial books are not reported as completed.
                processed++;
                if (imageTotal == 0 || imageMigrated != imageTotal
                        || !Objects.equals(currentSjh, scanMapper.findMigrationArchiveSjh(archiveId))) failed++;
                if (migrationJobMapper.updateArchiveProgress(id, processed, failed, calculateRate(processed,total),
                        currentSjh, imageTotal, imageMigrated, processedImages, failedImages) != 1) return;
            }
            cancelled |= Boolean.TRUE.equals(migrationJobMapper.isCancelRequested(id));
            checkFence(lease);
            settleClaimedJob(id, cancelled ? "cancelled" : failed > 0 ? "completed_with_errors" : "completed",
                    total, processed, failed, cancelled ? "已安全取消；下次从仍可领取的病案继续" :
                            failed > 0 ? "部分病案尚有未迁移图片，请核对等待重试、永久失败或编号异常" : null);
        } catch (MigrationExecutionFence.Unavailable lost){throw lost;
        } catch (Exception error) {
            checkFence(lease);
            logger.error("Archive migration job failed: jobId={}, type={}", id, error.getClass().getSimpleName());
            // The archive counter only includes books already settled. Do not replay uncertain uploads.
            settleClaimedJob(id, "failed", total, processed, failed, safeErrorMessage(error));
        } finally { invalidateSummaryCaches(); }
    }

    /** A completion request is not a completion fact. Read back the durable terminal row;
     * never retry a terminal write merely because its acknowledgement was lost. */
    private void settleClaimedJob(Long jobId, String status, long total, long processed, long failed, String errorMessage) {
        try {
            try {
                if (migrationJobMapper.complete(jobId, status, total, processed, failed,
                        calculateRate(processed, total), errorMessage, new Date()) != 1) {
                    logger.warn("Migration terminal update rejected: jobId={}", jobId);
                    return;
                }
            } catch (RuntimeException uncertain) {
                logger.warn("Migration terminal acknowledgement unknown: jobId={}, type={}", jobId, uncertain.getClass().getSimpleName());
            }
            MigrationJob current = migrationJobMapper.findById(jobId);
            if (current != null && current.getCompletedAt() != null
                    && (status.equals(current.getStatus()) || ("cancelled".equals(current.getStatus()) && Boolean.TRUE.equals(current.getCancelRequested())))
                    && Objects.equals(current.getTotalCount(), total)
                    && Objects.equals(current.getProcessedCount(), processed)
                    && Objects.equals(current.getFailedCount(), failed)) {
                logger.info("Migration job {} finished: status={}, processed={}, failed={}",
                        jobId, current.getStatus(), current.getProcessedCount(), current.getFailedCount());
            } else {
                logger.warn("Migration terminal outcome not confirmed: jobId={}", jobId);
            }
        } catch (RuntimeException unavailable) {
            logger.warn("Migration terminal outcome unavailable: jobId={}, type={}", jobId, unavailable.getClass().getSimpleName());
        } finally {
            invalidateSummaryCaches();
        }
    }

    private boolean isExecutingJob(MigrationJob job) {
        return job != null && ("running".equals(job.getStatus()) || "cancelling".equals(job.getStatus()));
    }

    private void cancelUnstartedJob(Long jobId) {
        if (migrationJobMapper.cancelUnstarted(jobId, new Date()) == 1) {
            invalidateSummaryCaches();
        }
    }

    private BigDecimal calculateRate(long processed, long total) {
        if (total <= 0) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(processed * 100.0 / total)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private OssUploadResult waitForSjh(Integer scanId, Scan scan) {
        String message = "上架号为空、少于 4 位或包含非数字字符，已保留原始图片并等待补齐";
        if(scanMapper.markMigrationWaitingSjh(scanId)!=1)return staleMigrationResult(scanId);
        logMigration(scanId, sourceResolver.describe(scan), null, "waiting_sjh", message, null, null);
        return new OssUploadResult(scanId, "waiting_sjh", message);
    }

    private OssUploadResult skippedResult(Integer scanId, String ossUrl, String message) {
        OssUploadResult result = new OssUploadResult();
        result.setScanId(scanId);
        result.setOssUrl(ossUrl);
        result.setStatus("skipped");
        result.setErrorMessage(message);
        return result;
    }

    private OssUploadResult failPermanently(Scan scan,String claimId,
                                             String sourceDescription,
                                             String errorCode,
                                             String message) {
        Integer scanId=scan.getId();
        if(scanMapper.markMigrationFailed(scan,claimId,errorCode)!=1)return releaseChangedOrStale(scan,claimId);
        logMigration(scanId, sourceDescription, null, "failed", message, null, null);
        return new OssUploadResult(scanId, "failed", message);
    }

    private OssUploadResult failTemporarilyOrPermanently(Scan scan,String claimId,
                                                          String sourceDescription,
                                                          int currentAttempt,
                                                          Exception error) {
        Integer scanId=scan.getId();
        String errorCode = classifyUploadError(error);
        String message = "迁移失败："+errorCode;
        if (currentAttempt >= MAX_ATTEMPTS || Set.of("OBJECT_CONFLICT","OSS_STORED_INTEGRITY").contains(errorCode)) {
            if(scanMapper.markMigrationFailed(scan,claimId,errorCode)!=1)return releaseChangedOrStale(scan,claimId);
            logMigration(scanId, sourceDescription, null, "failed", message, null, null);
            return new OssUploadResult(scanId, "failed", message);
        }

        long delaySeconds = Math.min(1800L, 60L * (1L << Math.max(0, currentAttempt - 1)));
        Date nextRetryAt = Date.from(Instant.now().plusSeconds(delaySeconds));
        if(scanMapper.markMigrationRetryWait(scan,claimId,errorCode,nextRetryAt)!=1)return releaseChangedOrStale(scan,claimId);
        logMigration(scanId, sourceDescription, null, "retry_wait", message, null, null);
        return new OssUploadResult(scanId, "retry_wait", message);
    }

    private OssUploadResult releaseChangedOrStale(Scan scan,String claimId){
        if(scanMapper.releaseChangedMigration(scan,claimId)==1)
            return new OssUploadResult(scan.getId(),"retry_wait","影像来源已改变，原领取已释放");
        return staleMigrationResult(scan.getId());
    }

    private OssUploadResult staleMigrationResult(Integer scanId){
        return new OssUploadResult(scanId,"failed","迁移领取已失效，未修改当前状态");
    }

    private String classifyUploadError(Exception error) {
        int depth=0;
        for(Throwable cause=error;cause!=null&&depth++<16;cause=cause.getCause()){
            if(cause instanceof NginxOnlyMigrationSourceResolver.SourceValidationException validation)return validation.code();
            if(cause instanceof MigrationTempFiles.UnsafeDirectory)return "LOCAL_TEMP_UNSAFE";
            if(cause instanceof OssServiceImpl.ObjectConflictException)return "OBJECT_CONFLICT";
            if(cause instanceof OssServiceImpl.StoredIntegrityException)return "OSS_STORED_INTEGRITY";
            if(cause instanceof OssServiceImpl.ConditionalWriteRejectedException)return "OSS_CONDITIONAL_WRITE_REJECTED";
            if(cause instanceof software.amazon.awssdk.services.s3.model.S3Exception s3){
                int status=s3.statusCode();
                if(status==401||status==403)return "SOURCE_OR_OSS_PERMISSION";
                if(status==429||status>=500)return "SOURCE_OR_OSS_IO_FAILED";
            }
            if(cause instanceof com.zjcxph.imgapi.storage.SourceHttpStatusException http){
                if(http.statusCode()==401||http.statusCode()==403)return "SOURCE_OR_OSS_PERMISSION";
                if(http.statusCode()==429||http.statusCode()>=500)return "SOURCE_OR_OSS_IO_FAILED";
            }
            if(cause instanceof java.net.SocketTimeoutException||cause instanceof software.amazon.awssdk.core.exception.ApiCallTimeoutException||cause instanceof software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException)return "SOURCE_OR_OSS_TIMEOUT";
            if(cause instanceof java.net.ConnectException)return "SOURCE_OR_OSS_CONNECTION";
            if(cause instanceof java.nio.file.FileSystemException fs&&fs.getReason()!=null
                &&fs.getReason().toLowerCase(Locale.ROOT).contains("no space"))return "LOCAL_DISK_SPACE";
            if(cause.getCause()==cause)break;
        }
        String message = safeErrorMessage(error).toLowerCase(Locale.ROOT);
        if (message.contains("同名对象") || message.contains("校验不一致")) {
            return "OBJECT_CONFLICT";
        }
        if (message.contains("timeout") || message.contains("timed out") || message.contains("超时")) {
            return "SOURCE_OR_OSS_TIMEOUT";
        }
        if (message.contains("connection") || message.contains("connect") || message.contains("连接")) {
            return "SOURCE_OR_OSS_CONNECTION";
        }
        if (message.contains("403")
                || message.contains("access denied")
                || message.contains("forbidden")
                || message.contains("无权限")) {
            return "SOURCE_OR_OSS_PERMISSION";
        }
        return "SOURCE_OR_OSS_IO_FAILED";
    }

    private void assertMigrationCanStart(String mode, String folder) {
        if (!canCreatePresignedUrl()) {
            throw new IllegalStateException("OSS 尚未完成配置，请先检查 endpoint、bucket 与访问凭据");
        }

        List<Scan> sample = getPendingMigrations(20, folder);
        if (sample.isEmpty()) {
            throw new IllegalStateException("当前范围没有到期且可领取的待迁移记录");
        }

        boolean anyReadable = sourceResolver.isLocalBasePathReadable()
                || sample.stream().anyMatch(sourceResolver::canRead);
        if (!anyReadable && !"pilot".equals(mode)) {
            throw new IllegalStateException("当前范围抽样未找到可读图片，请先限定真实目录执行试迁移");
        }
    }

    private void assertManualUploadAllowed() {
        if(migrationJobMapper.hasUnsettledImageClaims())
            throw new IllegalStateException("存在未确认的图片领取，请先完成离线恢复");
        if (hasActiveMigrationJob()) {
            throw new IllegalStateException("迁移任务运行期间不能执行手工上传，请先等待或安全取消任务");
        }
    }

    private boolean canCreatePresignedUrl() {
        // Existing isolated unit fixtures construct the service directly. Spring always injects the probe.
        return canSignLocally()&&(capabilityProbe==null||"passed".equals(capabilityProbe.readinessCheck().status()));
    }

    private boolean canSignLocally() {
        try {
            String probe = ossService.generatePresignedUrl(READINESS_PROBE_KEY);
            return probe != null && !probe.isBlank();
        } catch (Exception exception) {
            logger.debug("OSS readiness signing failed: type={}", exception.getClass().getSimpleName());
            return false;
        }
    }

    private long resolveRequestedCount(String mode, Integer requestedLimit, String confirmation) {
        return switch (mode) {
            case "pilot" -> normalizeLimit(requestedLimit, PILOT_DEFAULT_LIMIT, PILOT_MAX_LIMIT);
            case "batch" -> normalizeLimit(requestedLimit, BATCH_DEFAULT_LIMIT, BATCH_MAX_LIMIT);
            case "full" -> {
                if (!FULL_CONFIRMATION.equals(confirmation)) {
                    throw new IllegalArgumentException("全量迁移必须输入确认短语：" + FULL_CONFIRMATION);
                }
                yield Long.MAX_VALUE;
            }
            default -> throw new IllegalArgumentException("不支持的迁移模式: " + mode);
        };
    }

    private long normalizeLimit(Integer requestedLimit, int defaultLimit, int maxLimit) {
        int value = requestedLimit == null ? defaultLimit : requestedLimit;
        if (value <= 0 || value > maxLimit) {
            throw new IllegalArgumentException("迁移数量必须在 1 到 " + maxLimit + " 之间");
        }
        return value;
    }

    private String normalizeMode(String mode) {
        String normalized = trimToNull(mode);
        return normalized == null ? "pilot" : normalized.toLowerCase(Locale.ROOT);
    }

    private String normalizeFolder(String folder) {
        return trimToNull(folder);
    }

    private int safePendingLimit(int limit) {
        return Math.max(1, Math.min(limit, 1_000));
    }

    private long number(Map<String, Object> values, String key) {
        Object value = values == null ? null : values.get(key);
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private String buildOssKey(Scan scan) {
        return OssMigrationRoutePolicy.buildObjectKey(scan);
    }

    private String safeSegment(String value) {
        String normalized = trimToNull(value);
        if (normalized == null
                || normalized.equals(".")
                || normalized.equals("..")
                || normalized.contains("/")
                || normalized.contains("\\")
                || normalized.indexOf('\0') >= 0
                || normalized.contains(":")) {
            return null;
        }
        return normalized;
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String safeErrorMessage(Throwable error) {
        if (error == null || error.getMessage() == null || error.getMessage().isBlank()) {
            return error == null ? "未知错误" : error.getClass().getSimpleName();
        }
        String message = error.getMessage().trim();
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }

    private void invalidateScanSourceCachesAfterCommit(Integer scanId, Long archiveId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidateScanSourceCaches(scanId, archiveId);
                }
            });
        } else {
            invalidateScanSourceCaches(scanId, archiveId);
        }
    }

    private void invalidateScanSourceCaches(Integer scanId, Long archiveId) {
        // Migration bypasses ScanServiceImpl's cache eviction annotations.
        // Inspect the existing bounded caches by their actual result rather than
        // guessing the raw/normalized BAH/SJH aliases used to query an archive.
        for (String name : CacheConfig.SCAN_QUERY_CACHES) {
            try {
                Cache cache = cacheManager.getCache(name);
                if (cache == null) continue;
                if (CacheConfig.SCAN_BY_ID.equals(name)) {
                    cache.evict(scanId);
                } else if (cache instanceof GenerationAwareScanCache scanCache) {
                    scanCache.invalidateMatching(value -> containsMigratedScan(value, scanId, archiveId));
                } else if (cache instanceof CaffeineCache caffeine) {
                    var entries = caffeine.getNativeCache().asMap();
                    entries.forEach((key, value) -> {
                        if (containsMigratedScan(value, scanId, archiveId)) {
                            entries.remove(key, value);
                        }
                    });
                } else {
                    // A different provider has no portable entry enumeration.
                    cache.clear();
                }
            } catch (RuntimeException exception) {
                // The database/object update has already succeeded. A cache failure
                // must neither revert the migration state nor stop other evictions.
                // Log only the fixed cache name and error type, not cached data.
                logger.warn("OSS migration scan cache invalidation failed: cache={}, errorType={}",
                        name, exception.getClass().getSimpleName());
            }
        }
    }

    private boolean containsMigratedScan(Object value, Integer scanId, Long archiveId) {
        List<?> scans;
        if (value instanceof ArchiveLookupResult lookup) {
            if (archiveId != null && Objects.equals(archiveId, lookup.archiveId())) return true;
            scans = lookup.scans();
        } else if (value instanceof List<?> list) {
            scans = list;
        } else {
            return false;
        }
        return scans.stream().anyMatch(item -> item instanceof Scan cached
                && (Objects.equals(scanId, cached.getId())
                    || (archiveId != null && Objects.equals(archiveId, cached.getArchiveId()))));
    }

    private void invalidateSummaryCaches() {
        // A query that began before invalidation may finish later, but its
        // snapshot carries the previous generation and can no longer be reused.
        // Do not make migration writes wait on the potentially slow read locks.
        summaryGeneration.incrementAndGet();
    }

    private void logMigration(Integer scanId,
                              String sourceDescription,
                              String ossUrl,
                              String status,
                              String errorMessage,
                              Long fileSize,
                              String md5) {
        try {
            ImageMigrationLog log = new ImageMigrationLog();
            log.setScanId(scanId);
            log.setLocalPath(sourceDescription == null ? "" : sourceDescription);
            log.setOssUrl(ossUrl);
            log.setMigrationStatus(status);
            log.setErrorMessage(errorMessage);
            log.setFileSize(fileSize);
            log.setChecksumMd5(md5);
            if ("success".equals(status)) {
                log.setMigratedAt(new Date());
            }
            migrationLogMapper.insert(log);
        } catch (Exception exception) {
            logger.error("Failed to insert migration log for scanId={}", scanId, exception);
        }
    }
}
