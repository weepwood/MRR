package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit offline maintenance only. SQL exclusion is not an object-store worker lease. */
@Component
public final class MigrationMaintenanceRecovery {
    private final JdbcTemplate jdbc;
    private final MigrationJobMapper jobs;
    private final ScanMapper scans;
    private final TransactionTemplate transaction;
    public record Recovered(int jobs,int scans) {}

    public MigrationMaintenanceRecovery(JdbcTemplate jdbc,MigrationJobMapper jobs,ScanMapper scans,
                                        PlatformTransactionManager manager){
        this.jdbc=jdbc;this.jobs=jobs;this.scans=scans;
        this.transaction=new TransactionTemplate(manager);
        transaction.setTimeout(30);
    }

    public Recovered recoverExclusive(){
        return transaction.execute(status->{
            jdbc.execute("SET LOCAL lock_timeout='2s'");
            jdbc.execute("SET LOCAL statement_timeout='25s'");
            Boolean locked=jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?,?)",Boolean.class,
                MigrationExecutionFence.LOCK_NAMESPACE,MigrationExecutionFence.LOCK_ID);
            if(!Boolean.TRUE.equals(locked))throw new MigrationExecutionFence.Unavailable();
            // Obtain SQL write exclusions before any mutation. All external workers
            // must already be stopped by the operator; these locks cannot fence remote PUTs.
            jdbc.execute("LOCK TABLE app.migration_job, app.migration_archive_record, app.mr_scan IN SHARE ROW EXCLUSIVE MODE NOWAIT");
            int paused=jobs.pauseInterruptedAutomaticJobs();
            jobs.pauseRecoveredAutomaticBooks();
            int interrupted=jobs.interruptActiveJobs();
            jobs.settleOrphanBooks();
            int released=scans.recoverInterruptedMigrations();
            if (jobs.hasInterruptedWorkRemaining() || jobs.hasUnsettledImageClaims()) {
                throw new IllegalStateException("迁移恢复未完成，保留执行保护并回滚");
            }
            // Same transaction: never clear the durable guard if recovery rolls back.
            jdbc.update("DELETE FROM app.migration_execution_fence WHERE singleton");
            return new Recovered(paused+interrupted,released);
        });
    }
}
