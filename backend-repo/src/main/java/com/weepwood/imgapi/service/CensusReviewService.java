package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

/** Reviews are bound to one retained historical observation, never to an inferred live identity. */
@Service
public class CensusReviewService {
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final DeploymentReadinessService readiness;
    private final MaintenanceModeService maintenance;
    private final boolean enabled;
    public CensusReviewService(JdbcTemplate jdbc,MedicalAccess access,DeploymentReadinessService readiness,
            MaintenanceModeService maintenance,@Value("${app.data-quality.census-review-enabled:false}") boolean enabled) {
        this.jdbc=jdbc;this.access=access;this.readiness=readiness;this.maintenance=maintenance;this.enabled=enabled;
    }
    public record Event(int revision,String status,String actorId,String occurredAt) {}
    public record Context(boolean writable,boolean reviewable,String status,int revision,List<Event> events,Integer nextBefore) {}
    private record Scope(String table,String key,long job,long entity) {}
    private static Scope scope(String kind,long job,long entity) {
        if(job<=0) throw new BusinessException(400,"无效普查任务");
        return switch(kind==null?"":kind) {
            case "SCAN" -> {
                if(entity<Integer.MIN_VALUE || entity>Integer.MAX_VALUE) throw new BusinessException(400,"无效影像ID");
                yield new Scope("app.mrr_scan_census_issue","scan_id",job,entity);
            }
            case "SHELF" -> {
                if(entity<=0) throw new BusinessException(400,"无效上架号");
                yield new Scope("app.mrr_shelf_census_observation","shelf_number",job,entity);
            }
            default -> throw new BusinessException(400,"无效普查类型");
        };
    }
    private boolean writable(){return enabled && !readiness.isReadOnly() && !maintenance.isEnabled();}
    private void requireRead(){
        var session=AuthContext.getCurrentUser();
        if(session==null || session.getId()==null) throw new BusinessException(401,"请先登录");
        access.require(session.getId(),"system:manage","record:manage");
        jdbc.execute("SET LOCAL statement_timeout='4s'");
    }
    private boolean observation(Scope s,boolean lock) {
        // For shelf observations require at least one unresolved/exception signal.
        // A recorded vacant number alone is not an anomaly.
        String predicate="scan_id".equals(s.key())?"true":"""
                allocation_state IN ('UNKNOWN','CONFLICT','LIMIT_REACHED')
                OR (allocation_state='ALLOCATED' AND master_state<>'PRESENT')
                OR (allocation_state='VACANT' AND (master_state<>'ABSENT'
                    OR statistics_state<>'NO_MATCH_OBSERVED' OR box_state<>'NO_MATCH_OBSERVED'))
                OR master_state='CONFLICT'
                OR statistics_state IN ('LIMIT_REACHED','CODE_CONFLICT','MASTER_UNRESOLVED','LINK_TARGET_CONFLICT','UNLINKED_CANDIDATE')
                OR box_state IN ('LIMIT_REACHED','CODE_CONFLICT','MASTER_UNRESOLVED','LINK_TARGET_CONFLICT','UNLINKED_CANDIDATE')
                OR (master_state='PRESENT' AND (statistics_state='NO_MATCH_OBSERVED' OR box_state='NO_MATCH_OBSERVED'))
                OR box_exception_observed OR patient_state='NO_BAH_MATCH_OBSERVED' OR scan_state='NO_LINKED_ACTIVE_OBSERVED'
                """;
        var result=jdbc.queryForList("SELECT ("+predicate+") AS reviewable FROM "+s.table()
                +" WHERE job_id=? AND "+s.key()+"=?"+(lock?" FOR UPDATE":""),Boolean.class,s.job(),s.entity());
        if(result.isEmpty()) throw new BusinessException(404,"历史观测不存在");
        return Boolean.TRUE.equals(result.getFirst());
    }
    private List<Event> events(Scope s,int before,int limit) {
        return jdbc.query("SELECT revision,status,actor_id,occurred_at::text FROM app.mrr_census_review_event WHERE job_id=? AND "
                +s.key()+"=? AND (?=0 OR revision<?) ORDER BY revision DESC LIMIT ?",
                (rs,n)->new Event(rs.getInt(1),rs.getString(2),rs.getString(3),rs.getString(4)),s.job(),s.entity(),before,before,limit);
    }
    @Transactional(readOnly=true,timeout=5,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Context context(String kind,long job,long entity,int before) {
        if(before<0) throw new BusinessException(400,"无效历史游标");
        var scope=scope(kind,job,entity);
        requireRead();
        boolean reviewable=observation(scope,false);
        var latest=events(scope,0,1);
        var page=events(scope,before,51);
        var rows=List.copyOf(page.subList(0,Math.min(50,page.size())));
        return new Context(writable(),reviewable,latest.isEmpty()?"OPEN":latest.getFirst().status(),
                latest.isEmpty()?0:latest.getFirst().revision(),rows,page.size()>50?rows.getLast().revision():null);
    }
    @Transactional(timeout=5)
    public Event decide(String kind,long job,long entity,int expectedRevision,String action) {
        var scope=scope(kind,job,entity);
        if(expectedRevision<0 || expectedRevision==Integer.MAX_VALUE) throw new BusinessException(400,"无效复核版本");
        if(!writable()) throw new BusinessException(503,"普查复核已关闭或系统只读");
        jdbc.execute("SET LOCAL lock_timeout='1s'");
        jdbc.execute("SET LOCAL statement_timeout='4s'");
        var actor=access.requireCurrentWrite("system:manage","record:manage");
        if(!writable()) throw new BusinessException(503,"普查复核已关闭或系统只读");
        // Serialize decisions on the exact retained evidence row, not an unbounded result set.
        if(!observation(scope,true)) throw new BusinessException(409,"当前观测无待复核信号");
        var latest=events(scope,0,1);
        int revision=latest.isEmpty()?0:latest.getFirst().revision();
        String current=latest.isEmpty()?"OPEN":latest.getFirst().status();
        if(revision!=expectedRevision) throw new BusinessException(409,"复核版本已变化，请刷新");
        String next=switch(action==null?"":action) {
            case "CONFIRM" -> "OPEN".equals(current)?"CONFIRMED":null;
            case "DEFER" -> "OPEN".equals(current)?"DEFERRED":null;
            case "REOPEN" -> !"OPEN".equals(current)?"OPEN":null;
            default -> throw new BusinessException(400,"无效复核操作");
        };
        if(next==null) throw new BusinessException(409,"当前复核状态不允许此操作");
        if(!writable()) throw new BusinessException(503,"普查复核已关闭或系统只读");
        return jdbc.queryForObject("INSERT INTO app.mrr_census_review_event(job_id,"+scope.key()
                +",revision,status,actor_id) VALUES (?,?,?,?,?) RETURNING revision,status,actor_id,occurred_at::text",
                (rs,n)->new Event(rs.getInt(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                job,entity,revision+1,next,actor.getId());
    }
}
