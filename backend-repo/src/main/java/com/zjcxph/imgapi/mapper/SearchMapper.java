package com.zjcxph.imgapi.mapper;

import com.zjcxph.imgapi.entity.Patient;
import com.zjcxph.imgapi.utils.MedicalRecordCodeUtils;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface SearchMapper {
    String PATIENT_SELECT_COLUMNS = "id, idcard, bah, name, ruyuan, admissiontime, department, bingqu, chuangwei, sjh";
    // Bind the form to the row and its values, including successive edits in one transaction.
    String PATIENT_EDIT_COLUMNS = PATIENT_SELECT_COLUMNS
            + ", encode(sha256(convert_to(jsonb_build_array(" + PATIENT_SELECT_COLUMNS
            + ", xmin::text)::text, 'UTF8')), 'hex') AS editVersion";
    String BAH_SEARCH_EXPRESSION = "app.numeric_code_key(bah)";
    String SCAN_BAH_SEARCH_EXPRESSION = "app.numeric_code_key(BAH)";

    /*
     * 通过身份证号查询病案号
     */
    @Select("select " + PATIENT_SELECT_COLUMNS + " from mr_patient where idcard = #{idCard} " +
            "order by admissiontime desc nulls last, ruyuan desc nulls last, id desc")
    List<Patient> findBAHByIDCard(String idCard);

    @Select("""
            SELECT p.id,p.idcard AS "idCard",p.bah,p.sjh,p.name,p.ruyuan,p.admissiontime,p.department,p.bingqu,p.chuangwei,
                   p.archive_id AS "archiveId",a.bah AS "masterBah",a.sjh AS "masterSjh"
            FROM app.mr_patient p LEFT JOIN app.mr_archive a ON a.id=p.archive_id
            WHERE p.idcard=#{idCard}
            ORDER BY p.admissiontime DESC NULLS LAST,p.ruyuan DESC NULLS LAST,p.id DESC
            """)
    List<com.zjcxph.imgapi.entity.PatientArchiveSource> findArchiveSourcesByIdCard(@Param("idCard") String idCard);

    @Select("""
            WITH identity AS MATERIALIZED (
                SELECT a.id, a.bah, a.sjh, r.archive_id AS resolved_id,
                       r.resolution_state, r.candidate_count_lower_bound, r.rule_version
                FROM app.mr_archive a
                CROSS JOIN LATERAL app.resolve_archive_identity_v1(a.bah,a.sjh) r
                WHERE a.id=#{archiveId}
            )
            SELECT a.id AS "masterId", a.bah AS "masterBah", a.sjh AS "masterSjh",
                   a.resolved_id AS "resolvedArchiveId", a.resolution_state AS "resolutionState",
                   a.candidate_count_lower_bound AS "candidateCountLowerBound", a.rule_version AS "ruleVersion",
                   p.id AS "patientId", p.archive_id AS "patientArchiveId",
                   p.bah AS "patientBah", p.sjh AS "patientSjh",
                   p.name, p.department, p.admissiontime AS "admissionTime"
            FROM identity a LEFT JOIN app.mr_patient p
                ON p.archive_id=a.id AND a.resolved_id=a.id
                   AND a.resolution_state='UNIQUE_MATCH'
                   AND a.candidate_count_lower_bound=1 AND a.rule_version=1
            ORDER BY p.id LIMIT 2
            """)
    @org.apache.ibatis.annotations.Options(useCache = false, timeout = 4)
    List<com.zjcxph.imgapi.entity.ArchivePatientObservation> observeArchivePatient(@Param("archiveId") long archiveId);

    @Select("select " + PATIENT_EDIT_COLUMNS + " from mr_patient where id = #{id}")
    Patient findPatientById(@Param("id") Integer id);

    @Select("select " + PATIENT_EDIT_COLUMNS + ", archive_id as archiveId from mr_patient where id = #{id} for update")
    Patient findPatientByIdForUpdate(@Param("id") Integer id);

    @Select("""
            select exists (
                select 1
                from mr_patient
                where id <> #{id}
                  and bah is not distinct from #{bah}
                  and sjh is not distinct from #{sjh}
                  and name is not distinct from #{name}
                  and idcard is not distinct from #{idCard}
                  and ruyuan is not distinct from #{ruyuan}
                  and admissiontime is not distinct from #{admissiontime}
                  and department is not distinct from #{department}
                  and bingqu is not distinct from #{bingqu}
                  and chuangwei is not distinct from #{chuangwei}
            )
            """)
    boolean existsDuplicatePatient(Patient patient);

    @Update("""
            update mr_patient
            set idcard = #{idCard},
                bah = #{bah},
                sjh = #{sjh},
                name = #{name},
                ruyuan = #{ruyuan},
                admissiontime = #{admissiontime},
                department = #{department},
                bingqu = #{bingqu},
                chuangwei = #{chuangwei}
            where id = #{id} and archive_id is null
            """)
    int updatePatient(Patient patient);

    @Select("select " + PATIENT_SELECT_COLUMNS + " from mr_patient " +
            "where bah = #{normalizedBah} or " + BAH_SEARCH_EXPRESSION + " = #{searchCode}")
    List<Patient> findPatientByBah(
            @Param("normalizedBah") String normalizedBah,
            @Param("searchCode") String searchCode
    );

    /**
     * 查询病案号在实际影像记录中出现过的全部上架号，用于身份证搜索结果唯一定位档案袋。
     */
    @Select("select distinct SJH from mr_scan where " +
            "(BAH = #{normalizedBah} or " + SCAN_BAH_SEARCH_EXPRESSION + " = #{searchCode}) " +
            "and SJH is not null and trim(SJH) <> '' order by SJH")
    List<String> findSjhByBah(
            @Param("normalizedBah") String normalizedBah,
            @Param("searchCode") String searchCode
    );

    /**
     * 保留旧的一参数调用方式，内部自动兼容有无前导零的病案号。
     */
    default List<Patient> findPatientByBah(String bah) {
        return findPatientByBah(
                MedicalRecordCodeUtils.normalizeOrEmpty(bah),
                MedicalRecordCodeUtils.toSearchTerm(bah)
        );
    }

    String PATIENT_FILTER = """
            <if test="keyword != null and keyword != ''">
                <bind name="keywordPattern" value="@com.zjcxph.imgapi.utils.SearchPattern@containsPattern(keyword)"/>
                where (bah ilike #{keywordPattern} or name ilike #{keywordPattern}
                    or idcard ilike #{keywordPattern} or department ilike #{keywordPattern}
                    or bingqu ilike #{keywordPattern} or chuangwei ilike #{keywordPattern})
            </if>
            """;

    @Select("<script>select " + PATIENT_EDIT_COLUMNS + " from mr_patient " + PATIENT_FILTER +
            " order by id limit #{size} offset #{offset}</script>")
    List<Patient> findPatientEditPage(@Param("offset") int offset, @Param("size") int size, @Param("keyword") String keyword);

    @Select("<script>select " + PATIENT_SELECT_COLUMNS + " from mr_patient " + PATIENT_FILTER +
            " order by id limit #{size} offset #{offset}</script>")
    List<Patient> findAllPaginated(@Param("offset") int offset, @Param("size") int size, @Param("keyword") String keyword);

    @Select("<script>select count(*) from mr_patient " + PATIENT_FILTER + "</script>")
    int countAll(@Param("keyword") String keyword);
}
