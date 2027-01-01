package com.weepwood.imgapi.audit;

import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;

/** Candidate operational monitor: no HTTP endpoint, no business replay. */
@Service
@ConditionalOnProperty(name="mrr.audit.gap.enabled",havingValue="true")
public class MedicalAuditGapMonitor {
    // Both sweeps must agree on what constitutes a matching completion, including nullable targets.
    private static final String MATCHING_OUTCOME = """
        o.correlation_id=i.correlation_id AND o.phase='OUTCOME'
        AND ROW(i.request_id,i.actor_id,i.method,i.route,i.target) IS NOT DISTINCT FROM
            ROW(o.request_id,o.actor_id,o.method,o.route,o.target)
        """;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(MedicalAuditGapMonitor.class);
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final TransactionTemplate tx;
    private final AtomicLong open=new AtomicLong(-1);
    private final AtomicLong healthy=new AtomicLong(0);
    public MedicalAuditGapMonitor(JdbcTemplate jdbc, MedicalAccess access, PlatformTransactionManager manager, MeterRegistry metrics) {
        this.jdbc=jdbc; this.access=access;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(5);
        metrics.gauge("mrr.medical.audit.gap.open.lower.bound",open);
        metrics.gauge("mrr.medical.audit.gap.monitor.healthy",healthy);
    }
    public record Sweep(int detected,int recovered,long openLowerBound) {}
    @Scheduled(fixedDelayString="${mrr.audit.gap.delay-ms:60000}",initialDelayString="${mrr.audit.gap.delay-ms:60000}")
    public void scheduledSweep() {
        try { sweep(); }
        catch(RuntimeException failure) { log.error("Medical audit gap monitor unavailable: type={}",failure.getClass().getSimpleName()); }
    }
    private void budget() {
        jdbc.execute("SET LOCAL statement_timeout='3s'");
        jdbc.execute("SET LOCAL lock_timeout='1s'");
    }
    public synchronized Sweep sweep() {
        try {
            var result=tx.execute(status->{
                budget();
                int detected=jdbc.update("""
                    INSERT INTO app.medical_audit_gap(correlation_id)
                    SELECT i.correlation_id FROM app.medical_audit_event i
                    WHERE i.phase='INTENT' AND i.observed_at<CURRENT_TIMESTAMP-interval '10 minutes'
                      AND NOT EXISTS (SELECT 1 FROM app.medical_audit_event o WHERE %s)
                      AND NOT EXISTS (SELECT 1 FROM app.medical_audit_gap g WHERE g.correlation_id=i.correlation_id)
                    ORDER BY i.observed_at,i.correlation_id LIMIT 100
                    ON CONFLICT DO NOTHING
                    """.formatted(MATCHING_OUTCOME));
                int recovered=jdbc.update("""
                    UPDATE app.medical_audit_gap g SET recovered_at=clock_timestamp()
                    WHERE g.correlation_id IN (
                        SELECT p.correlation_id FROM app.medical_audit_gap p
                        JOIN app.medical_audit_event i ON i.correlation_id=p.correlation_id AND i.phase='INTENT'
                        JOIN app.medical_audit_event o ON %s
                        WHERE p.recovered_at IS NULL
                        ORDER BY p.detected_at,p.correlation_id LIMIT 100
                    ) AND g.recovered_at IS NULL
                    """.formatted(MATCHING_OUTCOME));
                long count=jdbc.queryForObject("SELECT count(*) FROM (SELECT 1 FROM app.medical_audit_gap WHERE recovered_at IS NULL LIMIT 1000) bounded",Long.class);
                return new Sweep(detected,recovered,count);
            });
            open.set(result.openLowerBound()); healthy.set(1);
            if(result.detected()>0 || result.recovered()>0)
                log.warn("Medical audit gap transition: detected={}, recovered={}",result.detected(),result.recovered());
            return result;
        } catch(RuntimeException failure) {
            open.set(-1); healthy.set(0); throw failure;
        }
    }
    /** Trusted internal caller only; current durable authorization, idempotent acknowledgement. */
    public boolean acknowledge(String correlation) {
        if(correlation==null || !correlation.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Invalid audit correlation");
        return Boolean.TRUE.equals(tx.execute(status->{
            budget();
            var actor=access.requireCurrentWrite("system:manage","record:manage");
            return jdbc.update("""
                UPDATE app.medical_audit_gap SET acknowledged_at=clock_timestamp(), acknowledged_by=?
                WHERE correlation_id=? AND acknowledged_at IS NULL
                """,actor.getId(),correlation)==1;
        }));
    }
}
