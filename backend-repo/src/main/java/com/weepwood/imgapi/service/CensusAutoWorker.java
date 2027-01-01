package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** One optional tick from the existing quality worker; no separate scheduled loop. */
@Component
public class CensusAutoWorker {
    private static final Logger LOG=LoggerFactory.getLogger(CensusAutoWorker.class);
    private final JdbcTemplate jdbc;
    private final ShelfCensusService shelf;
    private final ScanCensusService scan;
    private final DeploymentReadinessService readiness;
    private final MaintenanceModeService maintenance;
    private final TransactionTemplate control;
    private final boolean enabled,shelfEnabled,scanEnabled;
    private final int scanBatchSize;
    private record Target(String kind,long id,long revision) {}
    public CensusAutoWorker(JdbcTemplate jdbc,PlatformTransactionManager manager,ShelfCensusService shelf,
            ScanCensusService scan,DeploymentReadinessService readiness,MaintenanceModeService maintenance,
            @Value("${app.data-quality.census-auto-enabled:false}") boolean enabled,
            @Value("${app.data-quality.shelf-census-enabled:false}") boolean shelfEnabled,
            @Value("${app.data-quality.scan-census-enabled:false}") boolean scanEnabled,
            @Value("${app.data-quality.census-auto-scan-batch-size:250}") int scanBatchSize) {
        this.jdbc=jdbc;this.shelf=shelf;this.scan=scan;this.readiness=readiness;this.maintenance=maintenance;
        this.enabled=enabled;this.shelfEnabled=shelfEnabled;this.scanEnabled=scanEnabled;
        if(scanBatchSize<1 || scanBatchSize>1000) throw new IllegalArgumentException("Invalid scan batch size");
        this.scanBatchSize=scanBatchSize;
        control=new TransactionTemplate(manager);
        control.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        control.setTimeout(3);
    }
    private boolean available() {
        return enabled && (shelfEnabled || scanEnabled) && !readiness.isReadOnly() && !maintenance.isEnabled();
    }
    public void tick() {
        if(!available()) return;
        Target target=control.execute(tx->{
            jdbc.execute("SET LOCAL statement_timeout = '2s'");
            return jdbc.query("""
                    SELECT kind,id,revision FROM (
                        SELECT 'SHELF' AS kind,id,revision,updated_at
                        FROM app.mrr_shelf_census_job WHERE ? AND auto_run AND status='READY' AND next_attempt_at<=clock_timestamp()
                        UNION ALL
                        SELECT 'SCAN',id,revision,updated_at
                        FROM app.mrr_scan_census_job WHERE ? AND auto_run AND status='READY' AND next_attempt_at<=clock_timestamp()
                    ) due ORDER BY updated_at,kind,id LIMIT 1
                    """,(rs,n)->new Target(rs.getString(1),rs.getLong(2),rs.getLong(3)),shelfEnabled,scanEnabled)
                    .stream().findFirst().orElse(null);
        });
        if(target==null || !available()) return;
        try {
            if("SHELF".equals(target.kind())) shelf.advanceAutomatic(target.id(),target.revision());
            else scan.advanceAutomatic(target.id(),target.revision(),scanBatchSize);
        } catch(BusinessException failure) {
            if("RULE_CHANGED".equals(failure.getReasonCode())) fail(target,"RULE_CHANGED",true);
            else if(failure.getCode()==401 || failure.getCode()==403) fail(target,"OWNER_UNAUTHORIZED",true);
            else if(failure.getCode()!=409 && failure.getCode()!=429 && failure.getCode()!=503)
                fail(target,"BATCH_FAILED",false);
        } catch(RuntimeException failure) {
            fail(target,failure instanceof QueryTimeoutException?"BATCH_TIMEOUT":"BATCH_FAILED",false);
        }
    }
    private void fail(Target target,String code,boolean pause) {
        if(!available()) return;
        String table="SHELF".equals(target.kind())?"app.mrr_shelf_census_job":"app.mrr_scan_census_job";
        try {
            control.executeWithoutResult(tx->{
                jdbc.execute("SET LOCAL lock_timeout = '1s'");
                jdbc.execute("SET LOCAL statement_timeout = '2s'");
                // Compare revision after failed transaction rolled back. No overwrite of manual progress.
                jdbc.update("""
                        UPDATE %s SET consecutive_failures=LEAST(5,consecutive_failures+1),
                            last_failure=?,status=CASE WHEN ? OR consecutive_failures>=4 THEN 'PAUSED' ELSE 'READY' END,
                            next_attempt_at=clock_timestamp()+ (5 * power(2,consecutive_failures)) * interval '1 second',
                            revision=revision+1,updated_at=clock_timestamp()
                        WHERE id=? AND revision=? AND auto_run AND status='READY'
                        """.formatted(table),code,pause,target.id(),target.revision());
            });
        } catch(RuntimeException failure) {
            LOG.warn("Census retry checkpoint unavailable: {}",failure.getClass().getSimpleName());
        }
    }
}
