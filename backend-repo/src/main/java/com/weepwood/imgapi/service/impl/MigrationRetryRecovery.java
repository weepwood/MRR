package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class MigrationRetryRecovery {
    private final ScanMapper scanMapper;
    private final MigrationJobMapper migrationJobMapper;
    private final Runnable invalidate;

    MigrationRetryRecovery(ScanMapper scanMapper,
                           MigrationJobMapper migrationJobMapper,
                           Runnable invalidate) {
        this.scanMapper = scanMapper;
        this.migrationJobMapper = migrationJobMapper;
        this.invalidate = invalidate;
    }

    private static final Logger logger = LoggerFactory.getLogger(MigrationServiceImpl.class);
    private static final int MAX_MANUAL_RETRY_IDS = 1_000;

    void recover(boolean recoverOnStartup, MigrationMaintenanceRecovery maintenanceRecovery) {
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
                invalidate.run();
            }
        } catch (Exception exception) {
            logger.warn("Exclusive migration recovery refused: type={}",exception.getClass().getSimpleName());
        }
    }

    int retry(List<Integer> scanIds){
        if(migrationJobMapper.hasUnsettledImageClaims())
            throw new IllegalStateException("存在未确认的图片领取，请先完成离线恢复");
        if (migrationJobMapper.findLatestActive() != null) {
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
        if (uniqueIds.stream().anyMatch(id -> id <= 0)) {
            throw new IllegalArgumentException("scanIds 必须为正整数");
        }
        int updated = scanMapper.resetMigrationFailures(new ArrayList<>(uniqueIds));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidate.run();
                }
            });
        } else {
            invalidate.run();
        }
        return updated;
    }
}
