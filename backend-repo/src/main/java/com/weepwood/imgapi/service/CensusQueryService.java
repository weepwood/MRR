package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only persisted observations, not a live scan, repair decision or confirmed absence. */
@Service
@Transactional(readOnly=true,timeout=5)
public class CensusQueryService {
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final ShelfCensusService shelf;
    private final ScanCensusService scan;
    public CensusQueryService(JdbcTemplate jdbc,MedicalAccess access,ShelfCensusService shelf,ScanCensusService scan) {
        this.jdbc=jdbc;this.access=access;this.shelf=shelf;this.scan=scan;
    }
    public record Page(List<Map<String,Object>> rows,String nextCursor) {}
    public record ScanSummary(ScanCensusService.Job job,List<Map<String,Object>> categories,long classifiedAnomalies,boolean categoryCoverageComplete) {}
    public record ShelfGroups(Page page,long totalAnomalies,long attributed,long unresolved,long unclassified,boolean jobComplete) {}
    public record ShelfSummary(ShelfCensusService.Job job,List<Map<String,Object>> categories) {}
    private static final Set<String> LINK=Set.of("ACTIVITY_UNKNOWN","UNLINKED","ORPHAN","LINKED_WRONG_TARGET","LINKED_CODE_CONFLICT","LINKED_UNVERIFIED");
    private static final Set<String> CANDIDATE=Set.of("NOT_EVALUATED","IDENTITY_INSUFFICIENT","NO_CANDIDATE","AMBIGUOUS","CODE_CONFLICT","UNIQUE_CANDIDATE");
    private static final Set<String> SHELF_FILTERS=Set.of("ALL","GAP_UNVERIFIED","VACANT_REGISTERED","ALLOCATED_MASTER_ABSENT","ALLOCATION_CONFLICT","MASTER_CONFLICT","RELATION_CONFLICT","UNLINKED","LIMIT_REACHED","SCAN_NO_LINKED_ACTIVE","BOX_EXCEPTION");
    // Scope is a closed enum, not an SQL fragment from the request.
    private static String table(String kind) {
        return switch(kind) {
            case "SCAN" -> "app.mrr_scan_census_job";
            case "SHELF" -> "app.mrr_shelf_census_job";
            default -> throw new BusinessException(400,"无效普查类型");
        };
    }
    private void authorize() {
        var actor=AuthContext.getCurrentUser();
        if(actor==null || actor.getId()==null) throw new BusinessException(401,"请先登录");
        access.require(actor.getId(),"system:manage","record:manage");
        jdbc.execute("SET LOCAL statement_timeout='4s'");
    }
    private static void limit(int limit) {
        if(limit<1 || limit>100) throw new BusinessException(400,"分页大小必须为1至100");
    }
    private static Page page(List<Map<String,Object>> rows,int limit,String cursor) {
        var result=List.copyOf(rows.subList(0,Math.min(rows.size(),limit)));
        return new Page(result,rows.size()>limit?String.valueOf(result.getLast().get(cursor)):null);
    }
    public Page jobs(String kind,Long before,int limit) {
        limit(limit);
        String table=table(kind);
        if(before!=null && before<=0) throw new BusinessException(400,"无效任务游标");
        authorize();
        String range="SCAN".equals(kind)?"upper_id,after_id,anomaly_count,inactive_count,verified_count":"start_sjh::text AS start_sjh,end_sjh::text AS end_sjh,(end_sjh-start_sjh+1) AS total";
        String sql="SELECT id::text AS id,status,processed,revision::text AS revision,rule_version,auto_run,consecutive_failures,last_failure,"
                +"CASE WHEN isfinite(next_attempt_at) THEN next_attempt_at::text END AS next_attempt_at,created_at::text AS created_at,updated_at::text AS updated_at,"
                +range+" FROM "+table+(before==null?"":" WHERE id<?")+" ORDER BY "+table+".id DESC LIMIT ?";
        var rows=before==null?jdbc.queryForList(sql,limit+1):jdbc.queryForList(sql,before,limit+1);
        return page(rows,limit,"id");
    }
    @Transactional(readOnly=true,timeout=5,isolation=Isolation.REPEATABLE_READ)
    public ScanSummary scanSummary(long id) {
        authorize();
        var job=scan.status(id);
        var categories=jdbc.queryForList("SELECT link_state,candidate_state,observed_count FROM app.mrr_scan_census_category WHERE job_id=? ORDER BY link_state,candidate_state",id);
        long covered=categories.stream().mapToLong(row->((Number)row.get("observed_count")).longValue()).sum();
        return new ScanSummary(job,categories,covered,covered==job.anomalyCount());
    }
    @Transactional(readOnly=true,timeout=5,isolation=Isolation.REPEATABLE_READ)
    public ShelfSummary shelfSummary(long id) {
        authorize();
        var job=shelf.status(id);
        // At most 100000 rows per shelf task. Aggregate each dimension independently.
        var categories=jdbc.queryForList("""
                SELECT dimension,state,count(*) AS observed_count
                FROM app.mrr_shelf_census_observation o
                CROSS JOIN LATERAL (VALUES ('ALLOCATION',o.allocation_state),('MASTER',o.master_state),
                    ('STATISTICS',o.statistics_state),('BOX',o.box_state),('PATIENT',o.patient_state),('SCAN',o.scan_state),
                    ('BOX_EXCEPTION',CASE WHEN o.box_exception_observed THEN 'OBSERVED' ELSE 'NOT_OBSERVED' END)) AS v(dimension,state)
                WHERE o.job_id=? GROUP BY dimension,state ORDER BY dimension,state
                """,id);
        return new ShelfSummary(job,categories);
    }
    public Page scanIssues(long id,Integer after,String link,String candidate,int limit) {
        limit(limit);
        if((link!=null && !LINK.contains(link)) || (candidate!=null && !CANDIDATE.contains(candidate)))
            throw new BusinessException(400,"无效影像异常分类");
        authorize();scan.status(id);
        var args=new ArrayList<Object>();args.add(id);args.add(after==null?-2147483649L:after.longValue());
        String sql="SELECT scan_id,link_state,candidate_state,observed_at::text AS observed_at FROM app.mrr_scan_census_issue WHERE job_id=? AND scan_id>?";
        if(link!=null){sql+=" AND link_state=?";args.add(link);}
        if(candidate!=null){sql+=" AND candidate_state=?";args.add(candidate);}
        args.add(limit+1);
        return page(jdbc.queryForList(sql+" ORDER BY scan_id LIMIT ?",args.toArray()),limit,"scan_id");
    }
    /** Independent attribution coverage; never re-read current scan codes to explain history. */
    @Transactional(readOnly=true,timeout=5,isolation=Isolation.REPEATABLE_READ)
    public ShelfGroups scanShelfGroups(long id,long after,int limit) {
        limit(limit);
        if(after < -1) throw new BusinessException(400,"无效归集游标");
        authorize();
        var job=scan.status(id);
        var counts=jdbc.queryForMap("SELECT attributed_count,unresolved_count FROM app.mrr_scan_census_job WHERE id=?",id);
        long attributed=((Number)counts.get("attributed_count")).longValue();
        long unresolved=((Number)counts.get("unresolved_count")).longValue();
        var groups=page(jdbc.queryForList("""
                SELECT observed_shelf::text AS observed_shelf,observed_count,unlinked_count,no_candidate_count
                FROM app.mrr_scan_census_shelf WHERE job_id=? AND observed_shelf>?
                ORDER BY app.mrr_scan_census_shelf.observed_shelf LIMIT ?
                """,id,after,limit+1),limit,"observed_shelf");
        return new ShelfGroups(groups,job.anomalyCount(),attributed,unresolved,
                job.anomalyCount()-attributed-unresolved,"COMPLETED".equals(job.status()));
    }

    public Page scanShelfIssues(long id,long observedShelf,Integer after,int limit) {
        limit(limit);
        if(observedShelf<0) throw new BusinessException(400,"无效归集编号");
        authorize();scan.status(id);
        return page(jdbc.queryForList("""
                SELECT scan_id,link_state,candidate_state,observed_at::text AS observed_at
                FROM app.mrr_scan_census_issue WHERE job_id=? AND observed_shelf=? AND scan_id>?
                ORDER BY scan_id LIMIT ?
                """,id,observedShelf,after==null?-2147483649L:after.longValue(),limit+1),limit,"scan_id");
    }

    public Page shelfMatrix(long id,long after,String filter,int limit) {
        limit(limit);
        if(after<0 || filter==null || !SHELF_FILTERS.contains(filter)) throw new BusinessException(400,"无效矩阵筛选条件");
        authorize();shelf.status(id);
        String predicate=switch(filter) {
            case "GAP_UNVERIFIED" -> "allocation_state='UNKNOWN' AND master_state='ABSENT'";
            case "VACANT_REGISTERED" -> "allocation_state='VACANT'";
            case "ALLOCATED_MASTER_ABSENT" -> "allocation_state='ALLOCATED' AND master_state='ABSENT'";
            case "ALLOCATION_CONFLICT" -> "allocation_state='CONFLICT' OR (allocation_state='VACANT' AND (master_state<>'ABSENT' OR statistics_state<>'NO_MATCH_OBSERVED' OR box_state<>'NO_MATCH_OBSERVED'))";
            case "MASTER_CONFLICT" -> "master_state='CONFLICT'";
            case "RELATION_CONFLICT" -> "statistics_state IN ('CODE_CONFLICT','LINK_TARGET_CONFLICT') OR box_state IN ('CODE_CONFLICT','LINK_TARGET_CONFLICT')";
            case "UNLINKED" -> "statistics_state='UNLINKED_CANDIDATE' OR box_state='UNLINKED_CANDIDATE'";
            case "LIMIT_REACHED" -> "allocation_state='LIMIT_REACHED' OR statistics_state='LIMIT_REACHED' OR box_state='LIMIT_REACHED'";
            case "SCAN_NO_LINKED_ACTIVE" -> "scan_state='NO_LINKED_ACTIVE_OBSERVED'";
            case "BOX_EXCEPTION" -> "box_exception_observed";
            default -> "true";
        };
        return page(jdbc.queryForList("""
                SELECT shelf_number::text AS shelf_number,allocation_state,master_state,statistics_state,box_state,
                    box_exception_observed,patient_state,scan_state,observed_at::text AS observed_at
                FROM app.mrr_shelf_census_observation WHERE job_id=? AND shelf_number>? AND (%s)
                ORDER BY app.mrr_shelf_census_observation.shelf_number LIMIT ?
                """.formatted(predicate),id,after,limit+1),limit,"shelf_number");
    }
}
