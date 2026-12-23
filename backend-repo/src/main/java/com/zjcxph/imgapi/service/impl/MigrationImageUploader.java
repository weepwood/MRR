package com.zjcxph.imgapi.service.impl;

import com.zjcxph.imgapi.config.CacheConfig;
import com.zjcxph.imgapi.config.GenerationAwareScanCache;
import com.zjcxph.imgapi.dto.resp.OssUploadResult;
import com.zjcxph.imgapi.dto.resp.OssUploadResult.Outcome;
import com.zjcxph.imgapi.entity.ImageMigrationLog;
import com.zjcxph.imgapi.entity.Scan;
import com.zjcxph.imgapi.mapper.ImageMigrationLogMapper;
import com.zjcxph.imgapi.mapper.ScanMapper;
import com.zjcxph.imgapi.service.OssService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Instant;
import java.util.Date;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

final class MigrationImageUploader {
    private final OssService ossService;
    private final ScanMapper scanMapper;
    private final ImageMigrationLogMapper migrationLogMapper;
    private final MigrationSourceResolver sourceResolver;
    private final CacheManager cacheManager;

    MigrationImageUploader(OssService ossService,
                           ScanMapper scanMapper,
                           ImageMigrationLogMapper migrationLogMapper,
                           MigrationSourceResolver sourceResolver,
                           CacheManager cacheManager) {
        this.ossService = ossService;
        this.scanMapper = scanMapper;
        this.migrationLogMapper = migrationLogMapper;
        this.sourceResolver = sourceResolver;
        this.cacheManager = cacheManager;
    }

    private static final Logger logger = LoggerFactory.getLogger(MigrationServiceImpl.class);
    private org.springframework.scheduling.TaskScheduler warningScheduler;

    void setWarningScheduler(org.springframework.scheduling.TaskScheduler scheduler) {
        this.warningScheduler = scheduler;
    }

    // Observation only. A timeout cannot prove a remote PUT has stopped.
    private java.util.concurrent.ScheduledFuture<?> watchPut(Integer scanId) {
        if (warningScheduler == null) return null;
        try {
            return warningScheduler.schedule(
                () -> logger.warn("Migration PUT still pending; retaining execution lease: scanId={}", scanId),
                warningScheduler.getClock().instant().plusSeconds(30));
        } catch (org.springframework.core.task.TaskRejectedException unavailable) {
            logger.warn("Migration PUT warning scheduler unavailable");
            return null;
        }
    }

    private static final int MAX_ATTEMPTS = 3;
    private final Object[] objectWriteLocks=java.util.stream.IntStream.range(0,256).mapToObj(i->new Object()).toArray();

    OssUploadResult uploadLoadedScanForJob(Scan scan,MigrationExecutionFence.Lease lease) {
        if (scan == null || scan.getId() == null) {
            return new OssUploadResult(null, "failed", "扫描记录或 Scan ID 为空");
        }
        return uploadLoadedScanInternal(scan.getId(),scan,false,null,lease);
    }

    OssUploadResult uploadLoadedScanInternal(Integer scanId,Scan scan,boolean includeSignedUrl,MigrationStageMetrics metrics,MigrationExecutionFence.Lease lease) {
        return uploadLoadedScanInternal(scanId, scan, includeSignedUrl, metrics, lease, false);
    }

    OssUploadResult uploadManualArchivePage(Scan scan, MigrationExecutionFence.Lease lease) {
        return uploadLoadedScanInternal(scan.getId(), scan, true, null, lease, true);
    }

    private OssUploadResult uploadLoadedScanInternal(Integer scanId, Scan scan, boolean includeSignedUrl,
            MigrationStageMetrics metrics, MigrationExecutionFence.Lease lease, boolean wholeArchive) {
        if (scan.getOssUrl() != null && !scan.getOssUrl().isBlank()) {
            lease.check();
            return skippedResult(scanId, scan.getOssUrl(), "已迁移过");
        }

        if (!OssMigrationRoutePolicy.hasValidSjh(scan)) {
            lease.check();
            return waitForSjh(scanId, scan);
        }

        // Resolve metadata before claiming so a malformed source cannot strand a migrating row.
        String sourceDescription;
        String ossKey;
        try {
            sourceDescription = sourceResolver.describe(scan);
            ossKey = buildOssKey(scan);
        } catch (RuntimeException invalid) {
            throw new IllegalStateException("无法解析迁移来源", invalid);
        }
        lease.check();
        String claimId=java.util.UUID.randomUUID().toString();
        long phaseStart=System.nanoTime();
        int claimed;
        try {
            claimed = wholeArchive ? scanMapper.claimManualArchivePage(scan, claimId)
                    : scanMapper.markMigrationStarted(scan, claimId);
        }
        finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(phaseStart);}
        if (claimed == 0) {
            if (wholeArchive) {
                return new OssUploadResult(scanId, "failed", "病案影像身份或可迁移状态已变化，请重新核对", Outcome.STALE);
            }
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

        if(ossKey==null)return failPermanently(scan,claimId,sourceDescription,
                "INVALID_OSS_KEY","无法构建 OSS Object Key");
        int currentAttempt = (scan.getMigrationAttempts() == null ? 0 : scan.getMigrationAttempts()) + 1;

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

            OssService.PutOutcome put;
            synchronized(objectWriteLocks[Math.floorMod(ossKey.hashCode(),objectWriteLocks.length)]){
                lease.check();
                long checkStart=System.nanoTime();
                boolean exists, matches=false;
                try{
                    exists=ossService.doesObjectExist(ossKey);
                    if(exists)matches=ossService.verifyUploadIntegrity(ossKey,md5);
                }finally{if(metrics!=null)metrics.objectCheckNanos+=MigrationStageMetrics.elapsed(checkStart);}
                lease.check();
                if (exists) {
                    if (!matches) {
                        long conflictStart=System.nanoTime();
                        try{return failPermanently(scan,claimId,sourceDescription,"OBJECT_CONFLICT",
                            "OSS 已存在同名对象，但内容校验不一致");}
                        finally{if(metrics!=null)metrics.databaseNanos+=MigrationStageMetrics.elapsed(conflictStart);}
                    }
                    put = OssService.PutOutcome.REUSED;
                    if(metrics!=null)metrics.reusedBytes+=fileSize;
                    logger.info("OSS object already exists and matches source: scanId={}", scanId);
                } else {
                    lease.check();
                    if (metrics != null) metrics.putRequestedBytes += fileSize;
                    var warning = watchPut(scanId);
                    long putStart = System.nanoTime();
                    try {
                        put = ossService.uploadMeasured(sourcePath, ossKey, md5);
                        if (metrics != null) {
                            if (put == OssService.PutOutcome.WRITTEN) metrics.putConfirmedBytes += fileSize;
                            else if (put == OssService.PutOutcome.REUSED) metrics.reusedBytes += fileSize;
                        }
                    } finally {
                        if (warning != null) warning.cancel(false);
                        if (metrics != null) metrics.putNanos += MigrationStageMetrics.elapsed(putStart);
                    }
                }
            }

            lease.check();
            long databaseStart=System.nanoTime();
            try{
                int updated;
                try{
                    updated = wholeArchive
                            ? scanMapper.completeManualArchivePage(scan, currentAttempt, claimId, ossKey, fileSize, md5)
                            : scanMapper.completeClaimedMigration(scan, currentAttempt, claimId, ossKey, fileSize, md5);
                }catch(RuntimeException uncertain){
                    // A lost commit response is not proof of rollback. Never overwrite a terminal row.
                    try{updated=scanMapper.confirmCompletedMigration(scan,ossKey,fileSize,md5);}
                    catch(RuntimeException unavailable){updated=0;}
                    if(updated!=1){
                        // 提交可能已经生效。阻止旧来源重新填充缓存，仍保留未知结果供复核。
                        invalidateScanSourceCachesAfterCommit(scanId, scan.getArchiveId());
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
            result.setOutcome(put == OssService.PutOutcome.WRITTEN ? Outcome.WRITTEN
                    : put == OssService.PutOutcome.REUSED ? Outcome.REUSED : Outcome.CONFIRMED);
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
            lease.check();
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
            lease.check();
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
        result.setOutcome(ossUrl == null || ossUrl.isBlank() ? Outcome.DEFERRED : Outcome.REGISTERED);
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
            return new OssUploadResult(scan.getId(),"retry_wait","影像来源已改变，原领取已释放", Outcome.STALE);
        return staleMigrationResult(scan.getId());
    }

    private OssUploadResult staleMigrationResult(Integer scanId){
        return new OssUploadResult(scanId,"failed","迁移领取已失效，未修改当前状态", Outcome.STALE);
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
        String message = classificationText(error).toLowerCase(Locale.ROOT);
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

    private String buildOssKey(Scan scan) {
        return OssMigrationRoutePolicy.buildObjectKey(scan);
    }

    private String classificationText(Throwable error) {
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
                    scanCache.invalidateScan(scanId, archiveId);
                } else if (cache instanceof CaffeineCache caffeine) {
                    var entries = caffeine.getNativeCache().asMap();
                    entries.forEach((key, value) -> {
                        if (GenerationAwareScanCache.containsScan(value, scanId, archiveId)) {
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
            logger.error("Failed to insert migration log for scanId={}, type={}", scanId, exception.getClass().getSimpleName());
        }
    }
}
