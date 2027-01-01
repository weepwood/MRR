package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.req.MigrationJobRequest;
import com.weepwood.imgapi.dto.resp.MigrationReadinessDTO;
import com.weepwood.imgapi.dto.resp.MigrationStatisticsDTO;
import com.weepwood.imgapi.dto.resp.OssUploadResult;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.ImageMigrationLog;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.MigrationArchiveRecord;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.mapper.ImageMigrationLogMapper;
import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.MigrationService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.PaginationUtils;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import static com.weepwood.imgapi.service.impl.MigrationValues.trimToNull;
import static com.weepwood.imgapi.service.impl.MigrationValues.number;

@Service
public class MigrationServiceImpl implements MigrationService {

    private static final Logger logger = LoggerFactory.getLogger(MigrationServiceImpl.class);
    private static final int MAX_MANUAL_BAH_FILES = 2_000;
    private static final long STATISTICS_CACHE_MILLIS = 15_000L;
    private static final long FOLDER_CACHE_MILLIS = 60_000L;
    private static final String READINESS_PROBE_KEY = "__mrr_migration_readiness_probe__";

    private final OssService ossService;
    private final ScanMapper scanMapper;
    private final ImageMigrationLogMapper migrationLogMapper;
    private final MigrationJobMapper migrationJobMapper;
    private final MigrationSourceResolver sourceResolver;
    private final MigrationJobCoordinator jobs;
    private final MigrationRetryRecovery recovery;
    private final MigrationImageUploader uploader;
    private final MigrationBatchExecutor batch;
    private final MigrationExecutionFence executionFence;

    private final MigrationArchiveHistoryQuery archiveHistory;
    private final AtomicLong summaryGeneration = new AtomicLong();
    private final MigrationSummaryCache<MigrationStatisticsDTO> statisticsCache =
            new MigrationSummaryCache<>(STATISTICS_CACHE_MILLIS, summaryGeneration);
    private final MigrationSummaryCache<List<Map<String, Object>>> folderCache =
            new MigrationSummaryCache<>(FOLDER_CACHE_MILLIS, summaryGeneration);

    public MigrationServiceImpl(OssService ossService,
                                ScanMapper scanMapper,
                                ImageMigrationLogMapper migrationLogMapper,
                                MigrationJobMapper migrationJobMapper,
                                MigrationSourceResolver sourceResolver,
                                @Qualifier("migrationTaskExecutor") Executor migrationTaskExecutor,
                                CacheManager cacheManager,
                                MigrationExecutionFence executionFence,
                                PlatformTransactionManager transactionManager) {
        this.ossService = ossService;
        this.scanMapper = scanMapper;
        this.migrationLogMapper = migrationLogMapper;
        this.migrationJobMapper = migrationJobMapper;
        this.archiveHistory = new MigrationArchiveHistoryQuery(migrationJobMapper);
        this.sourceResolver = sourceResolver;
        this.uploader = new MigrationImageUploader(ossService, scanMapper, migrationLogMapper, sourceResolver, cacheManager);
        this.batch = new MigrationBatchExecutor(scanMapper, migrationJobMapper, uploader, archiveHistory, transactionManager,
                this::effectiveImageConcurrency, this::hasParallelDiskHeadroom, this::invalidateSummaryCaches);
        var planner = new MigrationJobPlanner(scanMapper, sourceResolver, this::canCreatePresignedUrl);
        this.jobs = new MigrationJobCoordinator(migrationJobMapper, planner, this::canCreatePresignedUrl,
                migrationTaskExecutor, batch::runMigrationJobOwned, this::invalidateSummaryCaches);
        this.recovery = new MigrationRetryRecovery(scanMapper, migrationJobMapper, this::invalidateSummaryCaches);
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

    @org.springframework.beans.factory.annotation.Autowired
    void configureUploadWarnings(org.springframework.scheduling.TaskScheduler scheduler) {
        uploader.setWarningScheduler(scheduler);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private MigrationMaintenanceRecovery maintenanceRecovery;
    @org.springframework.beans.factory.annotation.Autowired
    private com.weepwood.imgapi.service.OssCapabilityProbe capabilityProbe;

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
        recovery.recover(recoverOnStartup, maintenanceRecovery);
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
            try {
                return uploader.uploadLoadedScanInternal(scanId,scan,true,null,lease);
            } finally {
                invalidateSummaryCaches();
            }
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
            try {
                return uploader.uploadLoadedScanInternal(scan.getId(),scan,true,null,lease);
            } finally {
                invalidateSummaryCaches();
            }
        }
    }

    @Override
    public List<OssUploadResult> uploadByBah(String bah, String sjh) {
        String rawBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        String rawSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        if (!rawBah.matches("[0-9]{1,64}") || "0".equals(MedicalRecordCodeUtils.toSearchTerm(rawBah))) {
            throw new IllegalArgumentException("请输入有效病案号");
        }
        boolean high = MedicalRecordCodeUtils.requiresSjhForBah(rawBah);
        if ((high && rawSjh.isEmpty()) || (!rawSjh.isEmpty() && !rawSjh.matches("[0-9]{1,64}"))) {
            throw new IllegalArgumentException("请提供对应的有效上架号");
        }
        String bahKey = MedicalRecordCodeUtils.toSearchTerm(rawBah);
        String sjhKey = MedicalRecordCodeUtils.toSearchTerm(rawSjh);
        String shelf = high ? sjhKey : bahKey;
        try (var lease = acquireFence("manual")) {
            checkFence(lease);
            assertManualUploadAllowed();
            Long archive = scanMapper.resolveManualMigrationArchive(bahKey, sjhKey);
            if (archive == null || scanMapper.hasOutsideActiveScan(archive, true, shelf)) {
                throw new IllegalStateException("未能唯一确认整份病案，请核对编号及影像关联");
            }
            List<Scan> scans = scanMapper.findManualMigrationPages(archive, MAX_MANUAL_BAH_FILES + 1);
            if (scans == null || scans.isEmpty()) {
                throw new IllegalStateException("该病案没有可上传的有效影像");
            }
            if (scans.size() > MAX_MANUAL_BAH_FILES) {
                throw new IllegalArgumentException("该病案包含图片过多，请使用试迁移或批次迁移任务处理");
            }
            // Check the entire bounded set first. Never filter a conflicting page into a partial success.
            for (Scan scan : scans) {
                if (scan == null || scan.getId() == null || !archive.equals(scan.getArchiveId())
                        || scan.getUploadFlag() == null || scan.getUploadFlag() == 0
                        || !bahKey.equals(MedicalRecordCodeUtils.toSearchTerm(scan.getBah()))
                        || !OssMigrationRoutePolicy.hasValidSjh(scan)
                        || !shelf.equals(MedicalRecordCodeUtils.toSearchTerm(scan.getSjh()))) {
                    throw new IllegalStateException("病案影像关联或上架号不一致，已停止整份上传");
                }
            }
            List<OssUploadResult> results = new ArrayList<>(scans.size());
            try {
                for (Scan scan : scans) {
                    results.add(uploader.uploadManualArchivePage(scan, lease));
                }
                return results;
            } finally {
                // Earlier pages may be durable even if a later claim or lease check throws.
                invalidateSummaryCaches();
            }
        }
    }

    @Override
    public MigrationStatisticsDTO getStatistics() {
        return statisticsCache.get(() -> {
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

            return statistics;
        });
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
        return folderCache.get(() -> {
            var folders = scanMapper.findPendingFolders();
            return folders == null ? List.of() : List.copyOf(folders);
        });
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
            return jobs.create(request, automaticMaxImagesPerSecond, lease);
        }finally{closeAdmission(lease);}
    }

    @Override
    public MigrationJob pauseMigrationJob(Long id) {
        return jobs.pauseMigrationJob(id);
    }

    @Override
    public MigrationJob resumeMigrationJob(Long id) {
        var lease=acquireFence("job");
        try{
            checkFence(lease);
            return jobs.resume(id, lease);
        }finally{closeAdmission(lease);}
    }

    @Override
    public PageResult<MigrationArchiveRecord> listArchiveHistory(String status, String code, int page, int size) {
        return archiveHistory.list(trimToNull(status), trimToNull(code), page, size);
    }

    @Override
    public Map<String, Object> archiveHistorySummary() {
        return archiveHistory.summary();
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
            var safe=com.weepwood.imgapi.utils.MigrationLogPrivacy.migrationRecord(scan);
            Map<String,Object> row=new java.util.HashMap<>();
            row.put("scanId",safe.getId());row.put("status",safe.getMigrationStatus());
            row.put("errorCode",safe.getMigrationErrorCode());row.put("attempts",safe.getMigrationAttempts());
            row.put("nextRetryAt",safe.getMigrationNextRetryAt());rows.add(row);
        }
        return Map.of("list",rows,"hasMore",more,"nextAfterId",rows.isEmpty()?Math.max(0,afterId):rows.getLast().get("scanId"));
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
        return jobs.cancelMigrationJob(id);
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
            return recovery.retry(scanIds);
        }finally{if(!deferred)closeFence(lease);}
    }

    @Override
    public boolean hasActiveMigrationJob() {
        return migrationJobMapper.findLatestActive() != null;
    }

    private void runMigrationJob(Long jobId) {
        batch.runMigrationJobOwned(jobId,acquireFence("job"));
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

    private int safePendingLimit(int limit) {
        return Math.max(1, Math.min(limit, 1_000));
    }

    private void invalidateSummaryCaches() {
        // A query that began before invalidation may finish later, but its
        // snapshot carries the previous generation and can no longer be reused.
        // Do not make migration writes wait on the potentially slow read locks.
        summaryGeneration.incrementAndGet();
    }

}
