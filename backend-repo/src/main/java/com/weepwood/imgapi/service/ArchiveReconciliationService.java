package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;

/** Bounded live observations. No writes, identity confirmation, or source priority decisions. */
@Service
@Transactional(readOnly=true,timeout=5,isolation=Isolation.REPEATABLE_READ)
public class ArchiveReconciliationService {
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    public ArchiveReconciliationService(JdbcTemplate jdbc,MedicalAccess access) {
        this.jdbc=jdbc;this.access=access;
    }
    public record Page(List<Map<String,Object>> rows,String upperId,String nextCursor) {}
    private void authorize() {
        var actor=AuthContext.getCurrentUser();
        if(actor==null || actor.getId()==null) throw new BusinessException(401,"请先登录");
        access.require(actor.getId(),"system:manage","record:manage");
        jdbc.execute("SET LOCAL statement_timeout='4s'");
        jdbc.execute("SET LOCAL lock_timeout='1s'");
    }
    public Page page(String kind,Long after,Long upper,int limit) {
        String table=switch(kind==null?"":kind) {
            case "MASTER" -> "app.mr_archive";
            case "STATISTICS" -> "app.mr_statistics";
            case "BOX" -> "app.mr_archive_box_record";
            case "PATIENT" -> "app.mr_patient";
            default -> throw new BusinessException(400,"无效对账来源");
        };
        if(limit<1 || limit>100 || (after!=null && upper==null) || (after!=null && after>upper))
            throw new BusinessException(400,"无效对账分页范围");
        authorize();
        if(upper==null) {
            var bounds=jdbc.queryForMap("SELECT (SELECT id FROM "+table+" ORDER BY id LIMIT 1) AS lower_id,"
                +"(SELECT id FROM "+table+" ORDER BY id DESC LIMIT 1) AS upper_id");
            if(bounds.get("upper_id")==null) return new Page(List.of(),null,null);
            upper=((Number)bounds.get("upper_id")).longValue();
            if(((Number)bounds.get("lower_id")).longValue()==Long.MIN_VALUE)
                throw new BusinessException(409,"存在极小主键，当前诊断游标无法完整覆盖");
        }
        long cursor=after==null?Long.MIN_VALUE:after;
        // All IDs are strings to preserve bigint precision in the browser.
        var rows="MASTER".equals(kind)?jdbc.queryForList("""
                SELECT master_id::text AS id,identity_state,resolution_state,candidate_count_lower_bound,rule_version
                FROM app.archive_identity_census_v1(?,?,?) ORDER BY master_id
                """,cursor,upper,limit+1):"PATIENT".equals(kind)?jdbc.queryForList("""
                SELECT source_id::text AS id,current_archive_id::text AS current_archive_id,
                    candidate_archive_id::text AS candidate_archive_id,identity_state,resolution_state,link_state,proposal_state,
                    candidate_count_lower_bound,peer_count_lower_bound,rule_version
                FROM app.archive_patient_reconciliation_v1(?,?,?) ORDER BY source_id
                """,cursor,upper,limit+1):jdbc.queryForList("""
                SELECT source_id::text AS id,current_archive_id::text AS current_archive_id,
                    candidate_archive_id::text AS candidate_archive_id,identity_state,resolution_state,link_state,proposal_state,
                    candidate_count_lower_bound,rule_version,
                    candidate_field_states->>'patient_id' AS patient_id_state,
                    candidate_field_states->>'patient_name' AS patient_name_state,
                    candidate_field_states->>'inpatient_department' AS inpatient_department_state,
                    candidate_field_states->>'device_id' AS device_id_state,
                    candidate_field_states->>'operator_no' AS operator_no_state,
                    candidate_field_states->>'archive_type' AS archive_type_state,
                    candidate_field_states->>'archive_date' AS archive_date_state,
                    candidate_field_states->>'discharge_date' AS discharge_date_state,
                    candidate_field_states->>'page_count' AS page_count_state
                FROM app.archive_source_reconciliation_v1(?,?,?,?) ORDER BY source_id
                """,kind,cursor,upper,limit+1);
        var result=List.copyOf(rows.subList(0,Math.min(limit,rows.size())));
        return new Page(result,Long.toString(upper),rows.size()>limit?String.valueOf(result.getLast().get("id")):null);
    }
    public record FusionPreview(Map<String,Object> summary,List<Map<String,Object>> fields) {}
    public FusionPreview fusionPreview(String kind,long id) {
        if(!"STATISTICS".equals(kind) && !"BOX".equals(kind))
            throw new BusinessException(400,"无效融合来源");
        authorize();
        var rows=jdbc.queryForList("""
                SELECT source_id::text AS source_id,candidate_archive_id::text AS candidate_archive_id,
                    identity_state,resolution_state,plan_state,allocation_state,statistics_count_lower_bound,
                    box_count_lower_bound,conflicting_count_lower_bound,shelf_only_count_lower_bound,
                    field_name,field_action,distinct_value_count_lower_bound,rule_version
                FROM app.archive_fusion_preview_v1(?,?) ORDER BY field_name
                """,kind,id);
        if(rows.isEmpty()) throw new BusinessException(404,"当前来源记录不存在");
        var summary=new java.util.LinkedHashMap<>(rows.getFirst());
        summary.keySet().removeAll(java.util.Set.of("field_name","field_action","distinct_value_count_lower_bound"));
        var fields=rows.stream().map(row->{
            Map<String,Object> field=new java.util.LinkedHashMap<>();
            for(String key:List.of("field_name","field_action","distinct_value_count_lower_bound")) field.put(key,row.get(key));
            return field;
        }).toList();
        return new FusionPreview(summary,fields);
    }
    public Map<String,Object> support(long archiveId) {
        authorize();
        var rows=jdbc.queryForList("""
                SELECT s.master_id::text AS master_id,s.support_state,s.linked_count_lower_bound,
                    s.consistent_source_count_lower_bound,s.supporting_source_count_lower_bound,
                    c.selection_state,c.candidate_statistics_id::text AS candidate_statistics_id,
                    c.rule_version AS selection_rule_version
                FROM app.archive_statistics_support_v1(?) s
                JOIN app.archive_statistics_candidate_v1(?) c ON c.master_id=s.master_id
                """,archiveId,archiveId);
        if(rows.isEmpty()) throw new BusinessException(404,"当前主档不存在");
        return rows.getFirst();
    }
}
