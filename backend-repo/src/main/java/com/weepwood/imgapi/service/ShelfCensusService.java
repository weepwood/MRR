package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.repository.DataRelationRepository;
import com.weepwood.imgapi.security.MedicalAccess;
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

/** Explicit single-batch execution; no business-table mutation. */
@Service
public class ShelfCensusService {
    private final JdbcTemplate jdbc;
    private final DataRelationRepository relations;
    private final MedicalAccess access;
    private final DeploymentReadinessService readiness;
    private final MaintenanceModeService maintenance;
    private final boolean enabled;
    private final CensusExecutionGate gate;

    public ShelfCensusService(JdbcTemplate jdbc,DataRelationRepository relations,MedicalAccess access,
                              DeploymentReadinessService readiness,MaintenanceModeService maintenance,CensusExecutionGate gate,
                              @Value("${app.data-quality.shelf-census-enabled:false}") boolean enabled) {
        this.jdbc=jdbc; this.relations=relations; this.access=access;
        this.readiness=readiness; this.maintenance=maintenance; this.enabled=enabled;this.gate=gate;
    }
    public record Job(String id,String startSjh,String endSjh,int processed,int total,String status,String revision,int ruleVersion,boolean autoRun,int consecutiveFailures,String lastFailure,String nextAttemptAt) {}
    public record Observation(String shelfNumber,String allocationState,String masterState,String statisticsState,
                              String boxState,boolean boxExceptionObserved,String patientState,String scanState,String observedAt) {}
    public record Page(List<Observation> rows,String nextAfter) {}
    private static final int RULE_VERSION=1;
    private static final String FIELDS="id,start_sjh,end_sjh,processed,status,revision,rule_version,auto_run,consecutive_failures,last_failure,next_attempt_at";
    private static Job map(ResultSet rs,int n) throws SQLException {
        long start=rs.getLong("start_sjh"),end=rs.getLong("end_sjh");
        return new Job(rs.getString("id"),Long.toString(start),Long.toString(end),rs.getInt("processed"),
                Math.toIntExact(end-start+1),rs.getString("status"),rs.getString("revision"),rs.getInt("rule_version"),rs.getBoolean("auto_run"),rs.getInt("consecutive_failures"),rs.getString("last_failure"),rs.getString("next_attempt_at"));
    }
    private void requireAvailable() {
        if(!enabled || readiness.isReadOnly() || maintenance.isEnabled())
            throw new BusinessException(503,"上架号普查已关闭或系统只读");
    }
    private void prepareWrite() {
        if(!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("普查写入需要事务");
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
        return jdbc.query("SELECT "+FIELDS+" FROM app.mrr_shelf_census_job WHERE id=?"+(lock?" FOR UPDATE":""),
                ShelfCensusService::map,id).stream().findFirst()
                .orElseThrow(()->new BusinessException(404,"普查任务不存在"));
    }
    private Job lockExpected(long id,long revision) {
        var job=get(id,true);
        if(revision<0 || !Long.toString(revision).equals(job.revision()))
            throw new BusinessException(409,"普查任务版本已变化，请刷新");
        return job;
    }
    @Transactional(timeout=5)
    public Job create(long from,long to) { return create(from,to,false); }
    @Transactional(timeout=5)
    public Job create(long from,long to,boolean automatic) { return create(from,to,automatic,null); }
    @Transactional(timeout=5)
    public Job create(long from,long to,boolean automatic,UUID creationKey) {
        if(from<=0 || to<from || to-from>=100000)
            throw new BusinessException(400,"普查区间必须为正整数且最多100000个编号");
        long actor=actor();
        if(creationKey!=null) {
            var previous=jdbc.query("SELECT "+FIELDS+" FROM app.mrr_shelf_census_job WHERE requested_by=? AND creation_key=?",ShelfCensusService::map,actor,creationKey);
            if(!previous.isEmpty()) {
                var job=previous.getFirst();
                if(job.autoRun()!=automatic || !job.startSjh().equals(Long.toString(from)) || !job.endSjh().equals(Long.toString(to)))
                    throw new BusinessException(409,"创建请求参数已变化");
                return job;
            }
        }
        try {
            return jdbc.queryForObject("INSERT INTO app.mrr_shelf_census_job(start_sjh,end_sjh,requested_by,updated_by,rule_version,auto_run,creation_key) VALUES (?,?,?,?,?,?,?) RETURNING "+FIELDS,
                    ShelfCensusService::map,from,to,actor,actor,RULE_VERSION,automatic,creationKey);
        } catch(DuplicateKeyException conflict) {
            throw new BusinessException(409,"已有未结束的上架号普查");
        }
    }
    private long automaticOwner(long id,long expectedRevision) {
        prepareWrite();
        var owners=jdbc.queryForList("""
                SELECT requested_by FROM app.mrr_shelf_census_job
                WHERE id=? AND revision=? AND status='READY' AND auto_run
                    AND next_attempt_at<=clock_timestamp()
                """,Long.class,id,expectedRevision);
        if(owners.isEmpty()) throw new BusinessException(409,"任务当前不能自动执行");
        var actor=access.requireExecutionWrite(owners.getFirst(),"system:manage","record:manage");
        requireAvailable();
        return actor.getId();
    }
    @Transactional(timeout=5)
    public Job advance(long id,long expectedRevision) {
        return advanceBatch(id,expectedRevision,actor());
    }
    @Transactional(timeout=5)
    public Job advanceAutomatic(long id,long expectedRevision) {
        return advanceBatch(id,expectedRevision,automaticOwner(id,expectedRevision));
    }
    private Job advanceBatch(long id,long expectedRevision,long actor) {
        long started=gate.acquire();
        var job=lockExpected(id,expectedRevision);
        if(!"READY".equals(job.status())) throw new BusinessException(409,"任务当前不能执行");
        if(job.ruleVersion()!=RULE_VERSION) throw new BusinessException(409,"普查规则已更新，请新建任务","RULE_CHANGED");
        long from=Long.parseLong(job.startSjh())+job.processed();
        int size=Math.min(50,job.total()-job.processed());
        long to=from+(size-1L);
        var rows=relations.reconcileShelves(from,to);
        if(rows.size()!=size) throw new IllegalStateException("普查批次覆盖不完整");
        for(int i=0;i<size;i++) {
            var row=rows.get(i);
            long number=from+i;
            if(!Long.toString(number).equals(row.get("shelf_number")))
                throw new IllegalStateException("普查批次编号不连续");
            int written = jdbc.update("""
                    INSERT INTO app.mrr_shelf_census_observation
                    (job_id,shelf_number,allocation_state,master_state,statistics_state,box_state,
                     box_exception_observed,patient_state,scan_state,observed_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?::timestamptz)
                    """,id,number,row.get("allocation_state"),row.get("master_state"),row.get("statistics_state"),
                    row.get("box_state"),row.get("box_exception_observed"),row.get("patient_state"),row.get("scan_state"),
                    row.get("observed_at"));
            if (written != 1) {
                throw new IllegalStateException("上架号普查观测未完整写入");
            }
        }
        requireAvailable();
        int processed=job.processed()+size;
        var result=jdbc.queryForObject("UPDATE app.mrr_shelf_census_job SET processed=?,status=?,consecutive_failures=0,last_failure=NULL,next_attempt_at='-infinity',revision=revision+1,updated_by=?,updated_at=clock_timestamp() WHERE id=? RETURNING "+FIELDS,
                ShelfCensusService::map,processed,processed==job.total()?"COMPLETED":"READY",actor,id);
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
        return jdbc.queryForObject("UPDATE app.mrr_shelf_census_job SET status=?,consecutive_failures=0,last_failure=NULL,next_attempt_at='-infinity',revision=revision+1,updated_by=?,updated_at=clock_timestamp() WHERE id=? RETURNING "+FIELDS,
                ShelfCensusService::map,next,actor,id);
    }

    private void requireRead() {
        var session=com.weepwood.imgapi.utils.AuthContext.getCurrentUser();
        if(session==null || session.getId()==null) throw new BusinessException(401,"请先登录");
        access.require(session.getId(),"system:manage","record:manage");
    }
    @Transactional(readOnly=true,timeout=5)
    public Job status(long id) {
        requireRead();
        return get(id,false);
    }
    @Transactional(readOnly=true,timeout=5)
    public Page observations(long id,long after,int limit) {
        if(after<0 || limit<1 || limit>100) throw new BusinessException(400,"无效观测分页参数");
        requireRead();
        get(id,false);
        var rows=jdbc.query("""
                SELECT shelf_number,allocation_state,master_state,statistics_state,box_state,
                       box_exception_observed,patient_state,scan_state,observed_at
                FROM app.mrr_shelf_census_observation WHERE job_id=? AND shelf_number>?
                ORDER BY shelf_number LIMIT ?
                """,(rs,n)->new Observation(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                    rs.getString(5),rs.getBoolean(6),rs.getString(7),rs.getString(8),rs.getString(9)),id,after,limit+1);
        boolean more=rows.size()>limit;
        var page=List.copyOf(rows.subList(0,Math.min(limit,rows.size())));
        return new Page(page,more?page.getLast().shelfNumber():null);
    }
}
