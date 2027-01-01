package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.req.MigrationJobRequest;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.utils.AuthContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import static com.weepwood.imgapi.service.impl.MigrationValues.trimToNull;

final class MigrationJobPlanner {
    private final ScanMapper scanMapper;
    private final MigrationSourceResolver sourceResolver;
    private final BooleanSupplier canSign;

    MigrationJobPlanner(ScanMapper scanMapper,
                        MigrationSourceResolver sourceResolver,
                        BooleanSupplier canSign) {
        this.scanMapper = scanMapper;
        this.sourceResolver = sourceResolver;
        this.canSign = canSign;
    }

    private static final int PILOT_DEFAULT_LIMIT = 500;
    private static final int PILOT_MAX_LIMIT = 1_000;
    private static final int BATCH_DEFAULT_LIMIT = 10_000;
    private static final int BATCH_MAX_LIMIT = 100_000;
    private static final String FULL_CONFIRMATION = "确认全量迁移";

    MigrationJob plan(MigrationJobRequest request, int automaticMaxImagesPerSecond) {
        String mode = normalizeMode(request == null ? null : request.getMode());
        String folder = normalizeFolder(request == null ? null : request.getFolder());
        String unit = request == null ? null : trimToNull(request.getMigrationUnit());
        if ("auto".equals(mode)) {
            if (request == null || !"archive".equals(unit) || folder != null || request.getLimit()!=null
                    || trimToNull(request.getMinSjh())!=null || trimToNull(request.getMaxSjh())!=null)
                throw new IllegalArgumentException("自动迁移不接受手工批次、目录或范围限制");
            return createAutomaticJob(automaticMaxImagesPerSecond);
        }
        if ("archive".equals(unit)) {
            return createArchiveMigrationJob(request, mode, folder);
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
        return job;
    }

    private MigrationJob createArchiveMigrationJob(MigrationJobRequest request,String mode,String folder) {
        if (!"batch".equals(mode) || folder != null)
            throw new IllegalArgumentException("逐本迁移仅支持限定批次，不按图片目录拆分病案");
        int limit = (int) normalizeLimit(request.getLimit(), 100, 1000);
        String min = normalizeArchiveBound(request.getMinSjh());
        String max = normalizeArchiveBound(request.getMaxSjh());
        if (min != null && max != null && new java.math.BigInteger(min).compareTo(new java.math.BigInteger(max)) > 0)
            throw new IllegalArgumentException("最小上架号不能大于最大上架号");
        if (!canSign.getAsBoolean()) throw new IllegalStateException("OSS 尚未完成配置");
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
        return job;
    }

    private MigrationJob createAutomaticJob(int automaticMaxImagesPerSecond) {
        if (!canSign.getAsBoolean()) throw new IllegalStateException("OSS 尚未完成配置");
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
        return job;
    }

    private String normalizeArchiveBound(String value) {
        String normalized = trimToNull(value);
        if (normalized != null && !normalized.matches("[0-9]{1,64}"))
            throw new IllegalArgumentException("上架号范围必须为 1 至 64 位数字");
        return normalized;
    }

    private void assertMigrationCanStart(String mode, String folder) {
        if (!canSign.getAsBoolean()) {
            throw new IllegalStateException("OSS 尚未完成配置，请先检查 endpoint、bucket 与访问凭据");
        }

        List<Scan> sample = folder == null ? scanMapper.findPendingMigration(20) : scanMapper.findPendingByFolder(folder, 20);
        if (sample.isEmpty()) {
            throw new IllegalStateException("当前范围没有到期且可领取的待迁移记录");
        }

        boolean anyReadable = sourceResolver.isLocalBasePathReadable()
                || sample.stream().anyMatch(sourceResolver::canRead);
        if (!anyReadable && !"pilot".equals(mode)) {
            throw new IllegalStateException("当前范围抽样未找到可读图片，请先限定真实目录执行试迁移");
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
}
