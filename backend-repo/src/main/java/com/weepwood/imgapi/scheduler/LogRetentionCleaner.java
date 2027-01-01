package com.weepwood.imgapi.scheduler;

import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.dto.resp.LogRetentionCleanupResult;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.setting.SettingRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class LogRetentionCleaner {

    private static final Logger logger = LoggerFactory.getLogger(LogRetentionCleaner.class);

    private final LogMapper logMapper;
    private final RuntimeSettingStore settingStore;
    private final AtomicBoolean cleaning = new AtomicBoolean(false);

    public LogRetentionCleaner(LogMapper logMapper, RuntimeSettingStore settingStore) {
        this.logMapper = logMapper;
        this.settingStore = settingStore;
    }

    /**
     * 是否启用自动清理。取自系统设置，数据库留空时沿用 {@code app.log-retention.enabled}。
     */
    boolean isCleanupEnabled() {
        return settingStore.retentionEnabled();
    }

    /** 保留天数。取自系统设置，数据库留空时沿用 {@code app.log-retention.retention-days}。 */
    int retentionDays() {
        return settingStore.retentionLimit(SettingRegistry.ACCESS_LOG_RETENTION_DAYS);
    }

    /** 单批删除条数。 */
    int batchSize() {
        return settingStore.retentionLimit(SettingRegistry.ACCESS_LOG_CLEANUP_BATCH_SIZE);
    }

    /** 单次最多批次数。 */
    int maxBatchesPerRun() {
        return settingStore.retentionLimit(SettingRegistry.ACCESS_LOG_CLEANUP_MAX_BATCHES);
    }

    /**
     * 定时清理过期日志的调度任务。
     * <p>
     * 该方法由 Spring 调度器按照配置的 cron 表达式自动执行（默认每天凌晨 2:30 执行）。
     * 它会根据配置的保留天数自动删除超过保留期限的访问日志记录。
     * </p>
     * <p>
     * 注意：cron 表达式由 {@code @Scheduled} 在启动时解析，**不支持运行时修改**，
     * 因此未纳入系统设置（后台可配的是启用开关、保留天数、批大小与最大批次数）。
     * </p>
     *
     * @see #performCleanup(LocalDateTime, boolean) 实际执行清理逻辑的方法
     */
    @Scheduled(cron = "${app.log-retention.cron:0 30 2 * * ?}")
    public void cleanExpiredLogs() {
        performCleanup(null, false);
    }

    public LogRetentionCleanupResult cleanupNow() {
        return performCleanup(null, true);
    }

    public LogRetentionCleanupResult cleanupNow(LocalDateTime cutoff) {
        return performCleanup(cutoff, true);
    }

    /**
     * 执行日志清理的核心方法。
     * <p>
     * 该方法根据配置的保留天数，分批删除超过保留期限的访问日志记录。
     * 支持手动触发（forceWhenDisabled=true）即使在功能禁用状态下也能执行。
     * 采用分批删除策略以避免长时间锁定数据库表，每批删除的数量和最大批次数均可配置。
     * </p>
     *
     * @param providedCutoff 自定义的截止时间点。如果为 null，则根据当前时间和保留天数自动计算，
     *                       自定义截止时间只能延长实际留存期
     * @param forceWhenDisabled 是否在功能禁用时强制执行。true 表示即使配置中禁用了清理功能也会执行；
     *                          false 表示遵循配置中的启用/禁用状态
     * @return LogRetentionCleanupResult 包含清理执行结果的详细信息，包括：
     *         - enabled: 功能是否启用
     *         - skipped: 是否被跳过执行
     *         - success: 执行是否成功
     *         - message: 执行结果消息
     *         - retentionDays: 配置的保留天数
     *         - batchSize: 每批删除的记录数
     *         - maxBatchesPerRun: 单次执行的最大批次数
     *         - executedAt: 执行时间
     *         - cutoff: 用于判断日志过期的截止时间点
     *         - deleted: 实际删除的记录总数
     *         - remainingOlderThanCutoff: 截止时间点之前仍剩余的记录数
     *         - batches: 实际执行的批次数量
     */
    private LogRetentionCleanupResult performCleanup(LocalDateTime providedCutoff, boolean forceWhenDisabled) {
        if (!cleaning.compareAndSet(false, true)) {
            LogRetentionCleanupResult busy = new LogRetentionCleanupResult();
            busy.setExecutedAt(LocalDateTime.now());
            busy.setSkipped(true);
            busy.setSuccess(false);
            busy.setMessage("log retention cleanup already running");
            return busy;
        }
        try {
            return performCleanupOwned(providedCutoff, forceWhenDisabled);
        } finally {
            cleaning.set(false);
        }
    }

    private LogRetentionCleanupResult performCleanupOwned(LocalDateTime providedCutoff, boolean forceWhenDisabled) {
        // 初始化结果对象并填充基本配置信息
        boolean enabled = isCleanupEnabled();
        LogRetentionCleanupResult result = new LogRetentionCleanupResult();
        result.setEnabled(enabled);

        int retentionDays = retentionDays();
        int batchSize = Math.max(1, batchSize());
        int maxBatches = Math.max(1, maxBatchesPerRun());
        result.setRetentionDays(retentionDays);
        result.setBatchSize(batchSize);
        result.setMaxBatchesPerRun(maxBatches);
        result.setExecutedAt(LocalDateTime.now());

        // 检查功能是否被禁用且未设置强制执行
        if (!enabled && !forceWhenDisabled) {
            result.setSkipped(true);
            result.setSuccess(true);
            result.setMessage("log retention cleanup is disabled");
            return result;
        }

        // 验证保留天数的有效性
        if (retentionDays <= 0) {
            result.setSkipped(true);
            result.setSuccess(true);
            result.setMessage("retentionDays <= 0, cleanup skipped");
            logger.warn("access_log retention cleanup skipped because retentionDays <= 0");
            return result;
        }

        // 计算清理截止时间点
        LocalDateTime latestCutoff = result.getExecutedAt().minusDays(retentionDays);
        LocalDateTime cutoff = providedCutoff != null ? providedCutoff : latestCutoff;
        result.setCutoff(cutoff);
        if (cutoff.isAfter(latestCutoff)) {
            result.setSkipped(true);
            result.setSuccess(false);
            result.setMessage("清理截止时间不能缩短当前配置的日志保留期");
            return result;
        }
        int totalDeleted = 0;
        int batches = 0;
        boolean deletionInFlight = false;
        boolean checkingPolicy = false;

        try {
            // 分批删除过期日志，避免长时间锁表
            while (batches < maxBatches) {
                // 各批独立提交。策略变更或读取失败时只报告已确认结果，下一次由新策略重新计算。
                checkingPolicy = true;
                if (enabled != isCleanupEnabled() || retentionDays != retentionDays()
                        || batchSize != batchSize() || maxBatches != maxBatchesPerRun()) {
                    throw new IllegalStateException("Retention policy changed");
                }
                checkingPolicy = false;
                if (Thread.currentThread().isInterrupted()) {
                    result.setDeleted(totalDeleted);
                    result.setBatches(batches);
                    result.setSuccess(false);
                    result.setMessage("日志清理已中断，请核对已完成批次");
                    return result;
                }
                deletionInFlight = true;
                int deleted = logMapper.deleteOlderThan(cutoff, batchSize);
                if (deleted < 0 || deleted > batchSize) {
                    throw new IllegalStateException("Invalid cleanup batch acknowledgement");
                }
                deletionInFlight = false;
                if (deleted == 0) {
                    break;
                }
                totalDeleted += deleted;
                batches++;
            }

            // 统计剩余过期记录数并填充执行结果
            int remaining = logMapper.countOlderThan(cutoff);
            if (remaining < 0) throw new IllegalStateException("Invalid retention count");
            result.setDeleted(totalDeleted);
            result.setRemainingOlderThanCutoff(remaining);
            result.setRemainingCountKnown(true);
            result.setBatches(batches);
            result.setSuccess(true);
            if (totalDeleted > 0) {
                result.setMessage("log retention cleanup finished, deleted " + totalDeleted + " rows");
                logger.info(
                        "access_log retention cleanup finished, cutoff={}, deleted={}, remainingOlderThanCutoff={}, batches={}",
                        cutoff,
                        totalDeleted,
                        remaining,
                        batches
                );
            } else {
                result.setMessage("no expired logs found");
                logger.debug("access_log retention cleanup found no expired logs, cutoff={}", cutoff);
            }

            // 如果还有剩余过期记录但已达到最大批次数，记录警告信息
            if (remaining > 0 && batches < maxBatches) {
                result.setMessage("expired logs remain; verify concurrent writes before the next run");
            }
            if (remaining > 0 && batches >= maxBatches) {
                result.setMessage(result.getMessage() + ", more expired logs remain for the next run");
                logger.warn(
                        "access_log retention cleanup reached max batches, cutoff={}, remainingOlderThanCutoff={}, batchSize={}, maxBatches={}",
                        cutoff,
                        remaining,
                        batchSize,
                        maxBatches
                );
            }
        } catch (Exception ex) {
            // Earlier acknowledged batches may already be committed. Never report them as zero
            // or treat a lost acknowledgement as proof of rollback.
            result.setDeleted(totalDeleted);
            result.setBatches(batches);
            result.setDeletionOutcomeUncertain(deletionInFlight);
            result.setSuccess(false);
            result.setMessage(checkingPolicy
                    ? "日志清理已停止，留存策略变更或无法读取，请核对已完成批次"
                    : deletionInFlight
                    ? "log retention cleanup stopped; last deletion outcome unknown; verify before retry"
                    : "log retention cleanup stopped; remaining count unavailable");
            logger.error("access_log retention cleanup failed: type={}, confirmedDeleted={}, batches={}, deletionOutcomeUncertain={}",
                    ex.getClass().getSimpleName(), totalDeleted, batches, deletionInFlight);
        }

        return result;
    }
}
