package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Bounded execution of versioned scan-link observations. No repair. */
@Service
public class ScanCensusService {
    private static final int RULE_VERSION=1;
    private static final long BEFORE_FIRST_ID=-2147483649L;
    private static final String FIELDS="id,upper_id,after_id,processed,anomaly_count,inactive_count,verified_count,status,revision,rule_version,auto_run,consecutive_failures,last_failure,next_attempt_at";
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final DeploymentReadinessService readiness;
    private final MaintenanceModeService maintenance;
    private final boolean enabled;
    private final CensusExecutionGate gate;

    public ScanCensusService(JdbcTemplate jdbc,MedicalAccess access,DeploymentReadinessService readiness,
                             MaintenanceModeService maintenance,CensusExecutionGate gate,
                             @Value("${app.data-quality.scan-census-enabled:false}") boolean enabled) {
        this.jdbc=jdbc;this.access=access;this.readiness=readiness;this.maintenance=maintenance;this.enabled=enabled;this.gate=gate;
    }
    public record Job(String id,long upperId,long afterId,long processed,long anomalyCount,long inactiveCount,
                      long verifiedCount,String status,String revision,int ruleVersion,boolean autoRun,int consecutiveFailures,String lastFailure,String nextAttemptAt) {}
    public record Issue(int scanId,String linkState,String candidateState,String observedAt) {}
    public record Page(List<Issue> rows,Integer nextAfter) {}
    private static Job map(ResultSet rs,int n) throws SQLException {
        return new Job(rs.getString("id"),rs.getLong("upper_id"),rs.getLong("after_id"),
                rs.getLong("processed"),rs.getLong("anomaly_count"),rs.getLong("inactive_count"),
                rs.getLong("verified_count"),rs.getString("status"),rs.getString("revision"),rs.getInt("rule_version"),rs.getBoolean("auto_run"),rs.getInt("consecutive_failures"),rs.getString("last_failure"),rs.getString("next_attempt_at"));
    }
    private void requireAvailable() {
        if(!enabled || readiness.isReadOnly() || maintenance.isEnabled())
            throw new BusinessException(503,"影像普查已关闭或系统只读");
    }
    private void prepareWrite() {
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("影像普查写入需要事务");
        requireAvailable();
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '4s'");
    }
    private long actor() {
        prepareWrite();
        var actor=access.requireCurrentWrite("system:manage","record:manage");
        requireAvailable();
        return actor.getId();
    }
    private Job get(long id,boolean lock) {
        if(id<=0) throw new BusinessException(400,"无效普查任务");
        return jdbc.query("SELECT "+FIELDS+" FROM app.mrr_scan_census_job WHERE id=?"+(lock?" FOR UPDATE":""),
                ScanCensusService::map,id).stream().findFirst()
                .orElseThrow(()->new BusinessException(404,"普查任务不存在"));
    }
    private Job lockExpected(long id,long revision) {
        var job=get(id,true);
        if(revision<0 || !Long.toString(revision).equals(job.revision()))
            throw new BusinessException(409,"普查任务版本已变化，请刷新");
        return job;
    }

    @Transactional(timeout=5)
    public Job create() { return create(false); }
    @Transactional(timeout=5)
    public Job create(boolean automatic) { return create(automatic,null); }
    @Transactional(timeout=5)
    public Job create(boolean automatic,UUID creationKey) {
        long actor=actor();
        if(creationKey!=null) {
            var previous=jdbc.query("SELECT "+FIELDS+" FROM app.mrr_scan_census_job WHERE requested_by=? AND creation_key=?",ScanCensusService::map,actor,creationKey);
            if(!previous.isEmpty()) {
                var job=previous.getFirst();
                if(job.autoRun()!=automatic) throw new BusinessException(409,"创建请求参数已变化");
                return job;
            }
        }
        long upper=jdbc.queryForObject("SELECT coalesce((SELECT id::bigint FROM app.mr_scan ORDER BY id DESC LIMIT 1),?)",Long.class,BEFORE_FIRST_ID);
        try {
            return jdbc.queryForObject("""
                    INSERT INTO app.mrr_scan_census_job(upper_id,rule_version,status,requested_by,updated_by,auto_run,creation_key)
                    VALUES (?,?,?,?,?,?,?) RETURNING
                    """+FIELDS,ScanCensusService::map,upper,RULE_VERSION,
                    upper==BEFORE_FIRST_ID?"COMPLETED":"READY",actor,actor,automatic,creationKey);
        } catch(DuplicateKeyException conflict) {
            throw new BusinessException(409,"已有未结束的影像普查");
        }
    }

    private long automaticOwner(long id,long expectedRevision) {
        prepareWrite();
        var owners=jdbc.queryForList("""
                SELECT requested_by FROM app.mrr_scan_census_job
                WHERE id=? AND revision=? AND status='READY' AND auto_run
                    AND next_attempt_at<=clock_timestamp()
                """,Long.class,id,expectedRevision);
        if(owners.isEmpty()) throw new BusinessException(409,"任务当前不能自动执行");
        var actor=access.requireExecutionWrite(owners.getFirst(),"system:manage","record:manage");
        requireAvailable();
        return actor.getId();
    }
    @Transactional(timeout=5)
    public Job advance(long id,long expectedRevision,int batchSize) {
        return advanceBatch(id,expectedRevision,batchSize,actor());
    }
    @Transactional(timeout=5)
    public Job advanceAutomatic(long id,long expectedRevision,int batchSize) {
        return advanceBatch(id,expectedRevision,batchSize,automaticOwner(id,expectedRevision));
    }
    private Job advanceBatch(long id,long expectedRevision,int batchSize,long actor) {
        if(batchSize<1 || batchSize>1000) throw new BusinessException(400,"单批影像数量必须为1至1000");
        long started=gate.acquire();
        var job=lockExpected(id,expectedRevision);
        if(!"READY".equals(job.status())) throw new BusinessException(409,"任务当前不能执行");
        if(job.ruleVersion()!=RULE_VERSION) throw new BusinessException(409,"普查规则已更新，请新建任务","RULE_CHANGED");
        // Classification, issue insertion, counters and cursor update share a transaction.
        // A short batch exhausts the observed range, including holes in the integer PK.
        // 用本批 RETURNING 的分组键核对新增和累加，任一缺失都不推进游标。
        var result=jdbc.query("""
                WITH page AS MATERIALIZED (
                    SELECT * FROM app.scan_link_census_v1(?,?,?)
                ), summary AS (
                    SELECT count(*) AS scanned, max(scan_id)::bigint AS last_id,
                           count(*) FILTER (WHERE link_state='INACTIVE') AS inactive,
                           count(*) FILTER (WHERE link_state='LINKED_MATCH') AS verified
                    FROM page
                ), issues AS (
                    INSERT INTO app.mrr_scan_census_issue(job_id,scan_id,link_state,candidate_state,observed_at,observed_shelf)
                    SELECT ?,p.scan_id,p.link_state,p.candidate_state,statement_timestamp(),
                        app.scan_census_observed_shelf_v1(s.bah,s.sjh,p.link_state,p.candidate_state)
                    FROM page p JOIN app.mr_scan s ON s.id=p.scan_id
                    WHERE p.link_state NOT IN ('INACTIVE','LINKED_MATCH')
                    RETURNING job_id,scan_id,link_state,candidate_state,observed_shelf
                ), categories AS (
                    INSERT INTO app.mrr_scan_census_category AS c(job_id,link_state,candidate_state,observed_count)
                    SELECT job_id,link_state,candidate_state,count(*) FROM issues GROUP BY job_id,link_state,candidate_state
                    ON CONFLICT(job_id,link_state,candidate_state) DO UPDATE
                    SET observed_count=c.observed_count+EXCLUDED.observed_count
                    RETURNING c.link_state,c.candidate_state
                ), shelves AS (
                    INSERT INTO app.mrr_scan_census_shelf AS g(job_id,observed_shelf,observed_count,unlinked_count,no_candidate_count)
                    SELECT job_id,observed_shelf,count(*),
                        count(*) FILTER (WHERE link_state='UNLINKED'),
                        count(*) FILTER (WHERE candidate_state='NO_CANDIDATE')
                    FROM issues GROUP BY job_id,observed_shelf
                    ON CONFLICT(job_id,observed_shelf) DO UPDATE
                    SET observed_count=g.observed_count+EXCLUDED.observed_count,
                        unlinked_count=g.unlinked_count+EXCLUDED.unlinked_count,
                        no_candidate_count=g.no_candidate_count+EXCLUDED.no_candidate_count
                    RETURNING g.observed_shelf
                ), delta AS (
                    SELECT summary.*, (SELECT count(*) FROM issues) AS anomalies,
                           (SELECT count(*) FROM issues WHERE observed_shelf>0) AS attributed,
                           (SELECT count(*) FROM issues WHERE observed_shelf=0) AS unresolved,
                           CASE WHEN scanned<? THEN ? ELSE last_id END AS next_id
                    FROM summary
                )
                UPDATE app.mrr_scan_census_job j
                SET after_id=d.next_id, processed=j.processed+d.scanned,
                    anomaly_count=j.anomaly_count+d.anomalies,
                    attributed_count=j.attributed_count+d.attributed,unresolved_count=j.unresolved_count+d.unresolved,
                    inactive_count=j.inactive_count+d.inactive,
                    verified_count=j.verified_count+d.verified,
                    status=CASE WHEN d.next_id=j.upper_id THEN 'COMPLETED' ELSE 'READY' END,
                    consecutive_failures=0,last_failure=NULL,next_attempt_at='-infinity',
                    revision=j.revision+1,updated_by=?,updated_at=clock_timestamp()
                FROM delta d WHERE j.id=? AND j.revision=? AND j.status='READY'
                  AND NOT EXISTS (
                      SELECT link_state,candidate_state FROM issues
                      EXCEPT SELECT link_state,candidate_state FROM categories
                  )
                  AND NOT EXISTS (
                      SELECT observed_shelf FROM issues
                      EXCEPT SELECT observed_shelf FROM shelves
                  )
                RETURNING j.id,j.upper_id,j.after_id,j.processed,j.anomaly_count,j.inactive_count,j.verified_count,j.status,j.revision,j.rule_version,j.auto_run,j.consecutive_failures,j.last_failure,j.next_attempt_at
                """,ScanCensusService::map,job.afterId(),job.upperId(),batchSize,id,batchSize,job.upperId(),actor,id,expectedRevision)
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("影像普查汇总或进度未完整写入"));
        requireAvailable();
        gate.completed(started);
        return result;
    }

    @Transactional(timeout=5)
    public Job transition(long id,long expectedRevision,String action) {
        long actor=actor();
        var job=lockExpected(id,expectedRevision);
        String next=switch(action==null?"":action) {
            case "PAUSE" -> "READY".equals(job.status())?"PAUSED":null;
            case "RESUME" -> "PAUSED".equals(job.status())?"READY":null;
            case "CANCEL" -> Set.of("READY","PAUSED").contains(job.status())?"CANCELLED":null;
            default -> throw new BusinessException(400,"无效普查操作");
        };
        if(next==null) throw new BusinessException(409,"任务当前不能执行此操作");
        requireAvailable();
        return jdbc.queryForObject("UPDATE app.mrr_scan_census_job SET status=?,consecutive_failures=0,last_failure=NULL,next_attempt_at='-infinity',revision=revision+1,updated_by=?,updated_at=clock_timestamp() WHERE id=? RETURNING "+FIELDS,
                ScanCensusService::map,next,actor,id);
    }

    private void requireRead() {
        var session=AuthContext.getCurrentUser();
        if(session==null || session.getId()==null) throw new BusinessException(401,"请先登录");
        access.require(session.getId(),"system:manage","record:manage");
    }
    @Transactional(readOnly=true,timeout=5)
    public Job status(long id) {
        requireRead();
        return get(id,false);
    }
    @Transactional(readOnly=true,timeout=5)
    public Page issues(long id,Integer after,int limit) {
        if(limit<1 || limit>100) throw new BusinessException(400,"无效异常分页参数");
        requireRead();
        get(id,false);
        var rows=jdbc.query("""
                SELECT scan_id,link_state,candidate_state,observed_at
                FROM app.mrr_scan_census_issue WHERE job_id=? AND scan_id>?
                ORDER BY scan_id LIMIT ?
                """,(rs,n)->new Issue(rs.getInt(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                id,after==null?BEFORE_FIRST_ID:after.longValue(),limit+1);
        boolean more=rows.size()>limit;
        var page=List.copyOf(rows.subList(0,Math.min(limit,rows.size())));
        return new Page(page,more?page.getLast().scanId():null);
    }
}
