package com.zjcxph.imgapi.mapper;

import com.zjcxph.imgapi.entity.ArchiveRecord;
import com.zjcxph.imgapi.entity.Scan;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ArchiveRecordMapper {

    String DETAIL_SELECT = "SELECT a.id, a.sjh, a.bah, "
            + "a.patient_id AS \"patientId\", "
            + "a.patient_name AS \"patientName\", "
            + "a.inpatient_department AS \"inpatientDepartment\", "
            + "a.device_id AS \"deviceId\", "
            + "a.operator_no AS \"operatorNo\", "
            + "a.archive_date AS \"archiveDate\", "
            + "a.discharge_date AS \"dischargeDate\", "
            + "a.archive_type AS \"archiveType\", "
            + "a.page_count AS \"pageCount\", "
            + "a.source_statistics_id AS \"sourceStatisticsId\", "
            + "scan_totals.scan_count AS \"scanCount\", "
            + "scan_totals.scan_page_count AS \"scanPageCount\", "
            + "a.created_at AS \"createdAt\", "
            + "a.updated_at AS \"updatedAt\" "
            + "FROM mr_archive a CROSS JOIN LATERAL ("
            + "  SELECT COUNT(*) AS scan_count, COALESCE(SUM(s.pages), 0) AS scan_page_count "
            + "  FROM mr_scan s WHERE s.archive_id = a.id AND s.uploadflag <> 0"
            + ") scan_totals ";

    /** Internal minimal identity row; not a compatibility-detail projection. */
    record IdentityRow(Long id, String bah, String sjh) {}

    @ConstructorArgs({@Arg(column = "id", javaType = Long.class),
            @Arg(column = "bah", javaType = String.class),
            @Arg(column = "sjh", javaType = String.class)})
    @Select("SELECT id, bah, sjh FROM app.mr_archive WHERE id = #{id}")
    IdentityRow findIdentityById(@Param("id") Long id);

    @Select(DETAIL_SELECT + "WHERE a.id = #{id}")
    ArchiveRecord findById(@Param("id") Long id);

    @Select(DETAIL_SELECT
            + "WHERE a.id = app.resolve_archive_id(#{bah}, #{sjh}, FALSE)")
    ArchiveRecord findByCode(@Param("bah") String bah, @Param("sjh") String sjh);

    @Select("SELECT app.resolve_archive_id(#{bah}, #{sjh}, #{createWhenSjhPresent})")
    Long resolveArchiveId(
            @Param("bah") String bah,
            @Param("sjh") String sjh,
            @Param("createWhenSjhPresent") boolean createWhenSjhPresent
    );

    // Current archive view: same active-record predicate as DETAIL_SELECT.
    // Select business metadata only; storage locations and diagnostics are not response data.
    @Select("SELECT id, archive_id, brxh, bah, sjh, filename, btype, pages, uploaddate, uploadflag, "
            + "migration_status, migrated_at, file_size FROM mr_scan WHERE archive_id = #{archiveId} "
            + "AND uploadflag <> 0 ORDER BY pages NULLS LAST, id")
    List<Scan> findScans(@Param("archiveId") Long archiveId);
}
