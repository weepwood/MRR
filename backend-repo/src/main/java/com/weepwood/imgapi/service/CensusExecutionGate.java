package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** One transaction-scoped execution slot shared by both census types and quality-run admission. */
@Component
public class CensusExecutionGate {
    // Two-key namespace, distinct from MigrationExecutionFence and single-key advisory locks.
    public static final String TRY_LOCK_SQL="pg_try_advisory_xact_lock(1297240657,1)";
    private final JdbcTemplate jdbc;
    private final int minimumCooldownMs;

    public CensusExecutionGate(JdbcTemplate jdbc,
            @Value("${app.data-quality.census-min-cooldown-ms:250}") int minimumCooldownMs) {
        this.jdbc=jdbc;
        if(minimumCooldownMs<0 || minimumCooldownMs>5000)
            throw new IllegalArgumentException("Invalid census cooldown");
        this.minimumCooldownMs=minimumCooldownMs;
    }

    public long acquire() {
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("普查资源准入需要事务");
        // A new snapshot after successful acquisition is required to see a committed quality admission.
        if(!"read committed".equals(jdbc.queryForObject("SHOW transaction_isolation",String.class)))
            throw new IllegalStateException("普查资源准入需要 READ COMMITTED");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT "+TRY_LOCK_SQL,Boolean.class)))
            throw new BusinessException(409,"其他数据治理批次正在执行");
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM app.mrr_data_quality_run
                    WHERE task_managed AND status IN ('PENDING','RUNNING','CANCEL_REQUESTED'))
                """,Boolean.class)))
            throw new BusinessException(409,"已有活动数据质量检查");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT next_allowed_at<=clock_timestamp() FROM app.mrr_census_execution_budget WHERE singleton
                """,Boolean.class)))
            throw new BusinessException(429,"普查批次正在冷却，请稍后重试");
        return System.nanoTime();
    }

    /** Persist cooldown with the successful batch; a failed transaction never publishes progress. */
    public void completed(long startedNanos) {
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("普查资源结算需要事务");
        long duration=Math.max(0,Math.min(Integer.MAX_VALUE,(System.nanoTime()-startedNanos)/1_000_000));
        int cooldown=minimumCooldownMs==0?0:(int)Math.min(5000,Math.max(minimumCooldownMs,duration));
        if(jdbc.update("""
                UPDATE app.mrr_census_execution_budget
                SET last_duration_ms=?,next_allowed_at=clock_timestamp()+ (?::integer * interval '1 millisecond')
                WHERE singleton
                """,(int)duration,cooldown)!=1)
            throw new IllegalStateException("普查资源检查点不可用");
    }
}
