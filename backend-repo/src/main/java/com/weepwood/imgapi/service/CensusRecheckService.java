package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.repository.DataRelationRepository;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Bounded current observation. Never changes a review or claims that a historical case is resolved. */
@Service
public class CensusRecheckService {
    private final JdbcTemplate jdbc;
    private final DataRelationRepository relations;
    private final MedicalAccess access;
    private final MaintenanceModeService maintenance;
    private final boolean enabled;

    public CensusRecheckService(JdbcTemplate jdbc, DataRelationRepository relations, MedicalAccess access,
            MaintenanceModeService maintenance,
            @Value("${app.data-quality.census-recheck-enabled:false}") boolean enabled) {
        this.jdbc=jdbc; this.relations=relations; this.access=access;
        this.maintenance=maintenance; this.enabled=enabled;
    }

    public record Comparison(String dimension,String historical,String current) {}
    public record Recheck(String outcome,String identityComparison,String historicalObservedAt,
                          String currentObservedAt,List<Comparison> comparisons) {}

    @Transactional(readOnly=true,timeout=5,isolation=Isolation.REPEATABLE_READ)
    public Recheck recheck(String kind,long job,long entity) {
        if(job<=0 || (!"SCAN".equals(kind) && !"SHELF".equals(kind)))
            throw new BusinessException(400,"无效普查复验范围");
        if(("SCAN".equals(kind) && (entity<Integer.MIN_VALUE || entity>Integer.MAX_VALUE))
                || ("SHELF".equals(kind) && entity<=0))
            throw new BusinessException(400,"无效复验编号");
        var actor=AuthContext.getCurrentUser();
        if(actor==null || actor.getId()==null) throw new BusinessException(401,"请先登录");
        access.require(actor.getId(),"system:manage","record:manage");
        if(!enabled || maintenance.isEnabled()) throw new BusinessException(503,"当前数据复验已关闭或系统维护中");
        jdbc.execute("SET LOCAL lock_timeout='1s'");
        jdbc.execute("SET LOCAL statement_timeout='4s'");
        return "SCAN".equals(kind)?scan(job,(int)entity):shelf(job,entity);
    }

    private static void requireRule(Map<String,Object> row) {
        if(!Integer.valueOf(1).equals(row.get("rule_version")))
            throw new BusinessException(409,"历史检查规则不支持当前复验");
    }
    private static String value(Map<String,Object> row,String key) {
        return Objects.toString(row.get(key),null);
    }

    private Recheck scan(long job,int scanId) {
        var rows=jdbc.queryForList("""
                SELECT h.link_state AS old_link,h.candidate_state AS old_candidate,h.observed_shelf,
                       h.observed_at::text AS historical_at,j.rule_version,
                       s.id IS NOT NULL AS current_present,
                       c.link_state AS current_link,c.candidate_state AS current_candidate,
                       app.scan_census_observed_shelf_v1(s.bah,s.sjh,'LINKED_MATCH','UNIQUE_CANDIDATE') AS current_shelf,
                       statement_timestamp()::text AS current_at
                FROM app.mrr_scan_census_issue h
                JOIN app.mrr_scan_census_job j ON j.id=h.job_id
                LEFT JOIN app.mr_scan s ON s.id=h.scan_id
                LEFT JOIN LATERAL app.scan_link_census_v1(h.scan_id::bigint-1,h.scan_id::bigint,1) c ON true
                WHERE h.job_id=? AND h.scan_id=?
                """,job,scanId);
        if(rows.isEmpty()) throw new BusinessException(404,"历史影像异常不存在");
        var row=rows.getFirst();
        requireRule(row);
        String link=value(row,"current_link"),candidate=value(row,"current_candidate");
        Long previous=(Long)row.get("observed_shelf"),current=(Long)row.get("current_shelf");
        boolean present=Boolean.TRUE.equals(row.get("current_present"));
        String identity=!present?"RECORD_UNAVAILABLE":
                previous==null || previous<=0?"HISTORICAL_SHELF_UNAVAILABLE":
                current==null || current<=0?"CURRENT_SHELF_UNAVAILABLE":
                previous.equals(current)?"SAME_SHELF_OBSERVED":"SHELF_CHANGED";
        String outcome;
        if(!present) outcome="RECORD_UNAVAILABLE";
        else if(link==null || candidate==null) outcome="CHECK_INCOMPLETE";
        else if("SHELF_CHANGED".equals(identity)) outcome="SHELF_CHANGED";
        else if("INACTIVE".equals(link)) outcome="CURRENT_INACTIVE";
        else if("ACTIVITY_UNKNOWN".equals(link)) outcome="CURRENT_ACTIVITY_UNKNOWN";
        else if("AMBIGUOUS".equals(candidate)) outcome="CURRENT_AMBIGUOUS";
        else if(!"SAME_SHELF_OBSERVED".equals(identity)) outcome="IDENTITY_EVIDENCE_INSUFFICIENT";
        else if("LINKED_MATCH".equals(link) && "UNIQUE_CANDIDATE".equals(candidate)) outcome="CURRENT_LINK_MATCH";
        else outcome="CURRENT_LINK_ANOMALY";
        return new Recheck(outcome,identity,value(row,"historical_at"),value(row,"current_at"),List.of(
                new Comparison("LINK",value(row,"old_link"),link),
                new Comparison("CANDIDATE",value(row,"old_candidate"),candidate)));
    }

    private Recheck shelf(long job,long number) {
        var rows=jdbc.queryForList("""
                SELECT o.*,o.observed_at::text AS historical_at,j.rule_version
                FROM app.mrr_shelf_census_observation o JOIN app.mrr_shelf_census_job j ON j.id=o.job_id
                WHERE o.job_id=? AND o.shelf_number=?
                """,job,number);
        if(rows.isEmpty()) throw new BusinessException(404,"历史上架号观测不存在");
        var historical=rows.getFirst();
        requireRule(historical);
        var currentRows=relations.reconcileShelves(number,number);
        if(currentRows.size()!=1 || !Long.toString(number).equals(value(currentRows.getFirst(),"shelf_number")))
            throw new BusinessException(503,"当前编号观测不完整");
        var current=currentRows.getFirst();
        var comparisons=List.of(
                new Comparison("ALLOCATION",value(historical,"allocation_state"),value(current,"allocation_state")),
                new Comparison("MASTER",value(historical,"master_state"),value(current,"master_state")),
                new Comparison("STATISTICS",value(historical,"statistics_state"),value(current,"statistics_state")),
                new Comparison("BOX",value(historical,"box_state"),value(current,"box_state")),
                new Comparison("PATIENT",value(historical,"patient_state"),value(current,"patient_state")),
                new Comparison("SCAN",value(historical,"scan_state"),value(current,"scan_state")),
                new Comparison("BOX_EXCEPTION",Boolean.TRUE.equals(historical.get("box_exception_observed"))?"OBSERVED":"NOT_OBSERVED",
                        Boolean.TRUE.equals(current.get("box_exception_observed"))?"OBSERVED":"NOT_OBSERVED"));
        boolean limited=comparisons.stream().anyMatch(c->"LIMIT_REACHED".equals(c.current()) || c.current()==null);
        boolean changed=comparisons.stream().anyMatch(c->!Objects.equals(c.historical(),c.current()));
        return new Recheck(limited?"CHECK_INCOMPLETE":changed?"OBSERVATION_CHANGED":"OBSERVATION_UNCHANGED",
                "SAME_SHELF_QUERY",value(historical,"historical_at"),value(current,"observed_at"),comparisons);
    }
}
