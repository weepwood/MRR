package com.weepwood.imgapi.mapper;

import com.weepwood.imgapi.repository.ArchiveClaimGuard;
import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.dto.resp.ArchiveExportSummary;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;
import java.util.Map;

public interface ScanMapper extends ArchiveClaimGuard {
    String BAH_SEARCH_EXPRESSION = "app.numeric_code_key(BAH)";
    String SJH_SEARCH_EXPRESSION = "app.numeric_code_key(SJH)";
    String VALID_SJH_EXPRESSION = "(NULLIF(BTRIM(SJH), '') IS NOT NULL " +
            "AND LENGTH(BTRIM(SJH)) >= 4 AND BTRIM(SJH) ~ '^[0-9]+$')";
    String MIGRATION_ELIGIBLE_EXPRESSION = "(" + VALID_SJH_EXPRESSION + " AND " +
            "((migration_status IS NULL OR migration_status IN ('not_migrated', 'waiting_sjh')) " +
            "OR (migration_status = 'retry_wait' AND (migration_next_retry_at IS NULL " +
            "OR NOT migration_next_retry_at > statement_timestamp()))))";

    @Select("SELECT * FROM mr_scan WHERE uploadflag != 0 AND (" +
            "BAH = #{normalizedCode} " +
            "OR " + BAH_SEARCH_EXPRESSION + " = #{searchCode}) " +
            "ORDER BY pages, id")
    @Options(fetchSize = 256)
    List<Scan> findBAH(
            @Param("normalizedCode") String normalizedCode,
            @Param("searchCode") String searchCode
    );

    @Select("SELECT COUNT(*) FROM (SELECT id FROM app.mr_archive WHERE "
            + "CASE WHEN NULLIF(#{sjh}, '') IS NOT NULL "
            + "THEN app.numeric_code_key(sjh) = #{sjh} "
            + "ELSE app.numeric_code_key(bah) = #{bah} END LIMIT 2) candidates")
    int countArchiveCandidates(@Param("bah") String bah, @Param("sjh") String sjh);

    /**
     * 通过病案主表精确解析唯一 archive_id。查询操作不创建新的主档记录。
     */
    @Select("SELECT app.resolve_archive_id(" +
            "NULLIF(#{normalizedBah}, ''), NULLIF(#{normalizedSjh}, ''), FALSE)")
    Long resolveArchiveId(
            @Param("normalizedBah") String normalizedBah,
            @Param("normalizedSjh") String normalizedSjh
    );

    /**
     * 仅在精确解析失败时兼容历史补零差异；出现多个等价编号时返回 NULL，避免错误关联。
     */
    @Select("<script>"
            + "<choose>"
            + "<when test='sjhSearchCode != null and sjhSearchCode != \"\"'>"
            + "SELECT MIN(id) FROM mr_archive WHERE " + SJH_SEARCH_EXPRESSION + " = #{sjhSearchCode} "
            + "HAVING COUNT(*) = 1"
            + "</when>"
            + "<when test='bahSearchCode != null and bahSearchCode != \"\"'>"
            + "SELECT MIN(id) FROM mr_archive WHERE " + BAH_SEARCH_EXPRESSION + " = #{bahSearchCode} "
            + "HAVING COUNT(*) = 1"
            + "</when>"
            + "<otherwise>SELECT NULL::BIGINT</otherwise>"
            + "</choose>"
            + "</script>")
    Long resolveArchiveIdBySearchCode(
            @Param("bahSearchCode") String bahSearchCode,
            @Param("sjhSearchCode") String sjhSearchCode
    );

    /**
     * archive_id 快速路径。现有 idx_mr_scan_archive_pages 支持按主档过滤和稳定页序。
     */
    @Select("SELECT * FROM mr_scan WHERE archive_id = #{archiveId} " +
            "AND uploadflag != 0 ORDER BY pages, id")
    @Options(fetchSize = 256)
    List<Scan> findActiveByArchiveId(@Param("archiveId") Long archiveId);

    /**
     * A linked page proves neither completeness nor exclusivity. Use the same indexed
     * numeric key as the legacy selector, stopping on the first missing or foreign FK.
     * For repeated high BAHs the shelf is the scope, never the BAH alone.
     */
    @Select("""
            <script>
            SELECT EXISTS (
                SELECT 1 FROM app.mr_scan
                WHERE uploadflag != 0 AND archive_id IS DISTINCT FROM #{archiveId}
                <choose>
                    <when test="shelf">AND app.numeric_code_key(sjh) = #{code}</when>
                    <otherwise>AND app.numeric_code_key(bah) = #{code}</otherwise>
                </choose>
            )
            <if test="shelf and code != null and code.length() &lt; 8">
                OR (EXISTS (
                    SELECT 1 FROM app.mr_archive
                    WHERE id = #{archiveId} AND app.numeric_code_key(bah) = #{code}
                ) AND EXISTS (
                    SELECT 1 FROM app.mr_scan
                    WHERE uploadflag != 0 AND archive_id IS DISTINCT FROM #{archiveId}
                      AND app.numeric_code_key(bah) = #{code}
                ))
            </if>
            </script>
            """)
    @Options(timeout = 3)
    boolean hasOutsideActiveScan(@Param("archiveId") long archiveId,
                                 @Param("shelf") boolean shelf, @Param("code") String code);

    /** One metadata row for an already resolved archive; no paths or images enter the request heap. */
    @Select("SELECT COUNT(*)::integer AS item_count, "
            + "CASE WHEN BOOL_AND(file_size IS NOT NULL AND file_size > 0) "
            + "THEN LEAST(SUM(file_size), 9223372036854775807)::bigint "
            + "ELSE 0::bigint END AS estimated_bytes "
            + "FROM app.mr_scan WHERE archive_id = #{archiveId} AND uploadflag != 0")
    @ConstructorArgs({@Arg(column = "item_count", javaType = int.class),
            @Arg(column = "estimated_bytes", javaType = long.class)})
    @Options(timeout = 3)
    ArchiveExportSummary summarizeActiveByArchiveId(@Param("archiveId") Long archiveId);

    /**
     * 未完成 archive_id 关联的数据兼容查询。
     */
    String ACTIVE_BY_CODE = "<where>"
            + "uploadflag != 0 "
            + "<choose>"
            + "<when test='normalizedBah != null and normalizedBah != \"\" and normalizedSjh != null and normalizedSjh != \"\"'>"
            + "AND (BAH = #{normalizedBah} OR " + BAH_SEARCH_EXPRESSION + " = #{bahSearchCode}) "
            + "AND (SJH = #{normalizedSjh} OR " + SJH_SEARCH_EXPRESSION + " = #{sjhSearchCode})"
            + "</when>"
            + "<when test='normalizedBah != null and normalizedBah != \"\"'>"
            + "AND (BAH = #{normalizedBah} OR " + BAH_SEARCH_EXPRESSION + " = #{bahSearchCode})"
            + "</when>"
            + "<when test='normalizedSjh != null and normalizedSjh != \"\"'>"
            + "AND (SJH = #{normalizedSjh} OR " + SJH_SEARCH_EXPRESSION + " = #{sjhSearchCode})"
            + "</when>"
            + "<otherwise>AND 1 = 0</otherwise>"
            + "</choose>"
            + "</where>"
            + " ORDER BY pages, id";

    // xmin covers same-count replacements, edits and a committed change followed by a revert.
    // Keep the linked fast path and the legacy selector identical to the worker. No paths leave SQL.
    @Select("""
            <script>
            WITH picked AS MATERIALIZED (
                SELECT id, xmin::text AS revision, archive_id, bah, sjh FROM app.mr_scan
                <choose>
                    <when test="!selected.isEmpty()">
                        WHERE uploadflag != 0 AND id IN
                        <foreach collection="selected" item="id" open="(" separator="," close=")">#{id}</foreach>
                    </when>
                    <when test="archiveId != null">
                        WHERE uploadflag != 0 AND archive_id = #{archiveId}
                    </when>
                    <otherwise>
            """ + ACTIVE_BY_CODE + """
                    </otherwise>
                </choose>
                LIMIT (#{expectedCount}::bigint + 1)
            )
            SELECT encode(sha256(convert_to(string_agg(
                concat_ws(':', s.id, s.revision, coalesce(s.archive_id, 0), coalesce(a.xmin::text, '-'),
                          coalesce(p.id, 0), coalesce(p.xmin::text, '-')), ',' ORDER BY s.id), 'UTF8')), 'hex')
            FROM picked s
            LEFT JOIN app.mr_archive a ON a.id = s.archive_id
            LEFT JOIN app.mr_patient p ON p.archive_id = a.id
            HAVING count(*) = #{expectedCount}
               AND count(DISTINCT coalesce(s.archive_id, 0)) = 1
               AND bool_and(s.archive_id IS NULL OR a.id IS NOT NULL)
               AND bool_and(#{bahSearchCode} = '' OR app.numeric_code_key(s.bah) IS NOT DISTINCT FROM #{bahSearchCode})
               AND bool_and(#{sjhSearchCode} = '' OR app.numeric_code_key(s.sjh) IS NOT DISTINCT FROM #{sjhSearchCode})
            </script>
            """)
    @Options(timeout = 3, useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String archiveExportRevision(@Param("archiveId") Long archiveId,
                                 @Param("normalizedBah") String normalizedBah, @Param("bahSearchCode") String bahSearchCode,
                                 @Param("normalizedSjh") String normalizedSjh, @Param("sjhSearchCode") String sjhSearchCode,
                                 @Param("selected") List<Integer> selected, @Param("expectedCount") int expectedCount);

    // Only fields used by encounter validation, stable ordering and PathDO. A zero probe
    // is the compatibility setting: PostgreSQL LIMIT NULL does not truncate the archive.
    String EXPORT_COLUMNS = "id, archive_id, bah, sjh, pages, brxh, folder, filename, "
            + "source_type, source_node, source_ref, oss_url, file_size";
    String EXPORT_PROBE = " LIMIT NULLIF(#{probe}, 0)";

    @Select("SELECT " + EXPORT_COLUMNS + " FROM mr_scan WHERE archive_id = #{archiveId} "
            + "AND uploadflag != 0 ORDER BY pages, id" + EXPORT_PROBE)
    @Options(timeout = 3, fetchSize = 256)
    List<Scan> findExportByArchiveId(@Param("archiveId") Long archiveId, @Param("probe") long probe);

    @Select("<script>SELECT " + EXPORT_COLUMNS + " FROM mr_scan " + ACTIVE_BY_CODE + EXPORT_PROBE + "</script>")
    @Options(timeout = 3, fetchSize = 256)
    List<Scan> findExportByCode(
            @Param("normalizedBah") String normalizedBah,
            @Param("bahSearchCode") String bahSearchCode,
            @Param("normalizedSjh") String normalizedSjh,
            @Param("sjhSearchCode") String sjhSearchCode,
            @Param("probe") long probe
    );

    @Select("<script>SELECT * FROM mr_scan " + ACTIVE_BY_CODE + "</script>")
    @Options(fetchSize = 256)
    List<Scan> findByCode(
            @Param("normalizedBah") String normalizedBah,
            @Param("bahSearchCode") String bahSearchCode,
            @Param("normalizedSjh") String normalizedSjh,
            @Param("sjhSearchCode") String sjhSearchCode
    );

    List<PathDO> getImagePathList(@Param("ids") List<String> ids);

    List<Scan> findActiveByIds(@Param("ids") List<Integer> ids);

    @Update("UPDATE mr_scan SET btype = #{type} WHERE id = #{id}")
    int updateImageType(@Param("id") Integer id, @Param("type") Integer type);

    @Insert("INSERT INTO mr_scan (BRXH, BAH, sjh, filename, btype, pages, openerno, uploaddate, uploadflag, folder) " +
            "VALUES (#{brxh}, NULLIF(#{bah}, ''), NULLIF(#{sjh}, ''), #{filename}, #{btype}, #{pages}, #{openerNo}, #{uploadDate}, #{uploadFlag}, #{folder})")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insert(Scan scan);

    @Update("UPDATE mr_scan SET uploadflag = 0 WHERE id = #{id} AND uploadflag <> 0")
    int softDeleteById(Integer id);

    int update(Scan scan);

    @Select("SELECT id, bah, sjh, archive_id AS archiveId FROM mr_scan WHERE id = #{id} FOR UPDATE")
    Scan lockCodes(@Param("id") Integer id);

    /**
     * 兼容旧接口的有限查询。LIMIT 必须在数据库执行，不能加载全表后再截断。
     */
    @Select("SELECT * FROM mr_scan ORDER BY id LIMIT #{limit}")
    @Options(timeout = 3)
    List<Scan> findAll(@Param("limit") int limit);

    @Select("SELECT * FROM mr_scan WHERE id > #{afterId} ORDER BY id LIMIT #{limit}")
    @Options(timeout = 3)
    List<Scan> findAfterId(@Param("afterId") int afterId, @Param("limit") int limit);

    @Select("SELECT * FROM mr_scan WHERE id = #{id}")
    Scan findById(Integer id);

    @Select("SELECT * FROM mr_scan WHERE BAH = #{normalizedBah} " +
            "OR " + BAH_SEARCH_EXPRESSION + " = #{searchCode} ORDER BY pages LIMIT #{limit}")
    @Options(timeout = 3)
    List<Scan> findByBah(
            @Param("normalizedBah") String normalizedBah,
            @Param("searchCode") String searchCode,
            @Param("limit") int limit
    );

    @Select("SELECT * FROM mr_scan WHERE folder = #{folder} ORDER BY id LIMIT #{limit}")
    @Options(timeout = 3)
    List<Scan> findByFolder(@Param("folder") String folder, @Param("limit") int limit);

    @Select("SELECT * FROM mr_scan WHERE BRXH = #{brxh} ORDER BY id LIMIT #{limit}")
    @Options(timeout = 3)
    List<Scan> findByBrxh(@Param("brxh") String brxh, @Param("limit") int limit);

    @Select("SELECT * FROM mr_scan ORDER BY id LIMIT #{limit} OFFSET #{offset}")
    @Options(timeout = 3)
    List<Scan> findAllWithPagination(@Param("offset") int offset, @Param("limit") int limit);

    List<Scan> findByCondition(@Param("request") ScanRequest request, @Param("limit") int limit);

    List<Scan> findByConditionWithPagination(@Param("request") ScanRequest request,
                                              @Param("offset") int offset,
                                              @Param("limit") int limit);

    List<Scan> findByConditionAfterId(@Param("request") ScanRequest request, @Param("afterId") int afterId, @Param("limit") int limit);

    List<Scan> findLegacyConditionAfterId(@Param("request") ScanRequest request, @Param("afterId") int afterId, @Param("limit") int limit);

    long countByCondition(@Param("request") ScanRequest request);

    String MIGRATION_SOURCE_MATCH = """
              AND archive_id IS NOT DISTINCT FROM #{scan.archiveId,jdbcType=BIGINT}
              AND bah IS NOT DISTINCT FROM #{scan.bah,jdbcType=VARCHAR}
              AND sjh IS NOT DISTINCT FROM #{scan.sjh,jdbcType=VARCHAR}
              AND brxh IS NOT DISTINCT FROM #{scan.brxh,jdbcType=VARCHAR}
              AND filename IS NOT DISTINCT FROM #{scan.filename,jdbcType=VARCHAR}
              AND folder IS NOT DISTINCT FROM #{scan.folder,jdbcType=VARCHAR}
              AND source_type IS NOT DISTINCT FROM #{scan.sourceType,jdbcType=VARCHAR}
              AND source_node IS NOT DISTINCT FROM #{scan.sourceNode,jdbcType=VARCHAR}
              AND source_ref IS NOT DISTINCT FROM #{scan.sourceRef,jdbcType=VARCHAR}
            """;

    // The read-only resolver checks normalized duplicates, conflicting keys and the high-BAH rule.
    String UNIQUE_MIGRATION_IDENTITY = "resolution_state='UNIQUE_MATCH' AND candidate_count_lower_bound=1 AND rule_version=1";

    @Select("SELECT archive_id FROM app.resolve_archive_identity_v1(#{bah}, NULLIF(#{sjh}, '')) WHERE "
            + UNIQUE_MIGRATION_IDENTITY)
    @Options(timeout = 3, useCache = false)
    Long resolveManualMigrationArchive(@Param("bah") String bah, @Param("sjh") String sjh);

    @Select("SELECT * FROM app.mr_scan WHERE archive_id=#{archiveId} AND uploadflag<>0 ORDER BY pages,id LIMIT #{limit}")
    @Options(timeout = 3, useCache = false)
    List<Scan> findManualMigrationPages(@Param("archiveId") long archiveId, @Param("limit") int limit);

    // Added only to whole-archive claims and publication, never to unrelated batch/scan operations.
    String MANUAL_ARCHIVE_MATCH = " AND EXISTS (SELECT 1 FROM app.resolve_archive_identity_v1("
            + "#{scan.bah}, #{scan.sjh}) WHERE archive_id=#{scan.archiveId} AND " + UNIQUE_MIGRATION_IDENTITY + ")";

    // The object write is outside the database transaction. Commit only the still-current claim/source.
    String COMPLETE_MIGRATION_SQL = """
            UPDATE mr_scan SET oss_url=#{ossUrl},file_size=#{fileSize},checksum_md5=#{checksumMd5},
              migration_status='migrated',migration_attempts=0,migration_error_code=NULL,migration_next_retry_at=NULL,
              migration_updated_at=NOW(),migrated_at=NOW(),migration_claim_id=NULL
            WHERE id=#{scan.id} AND uploadflag<>0 AND (oss_url IS NULL OR oss_url='')
              AND migration_status='migrating' AND migration_attempts=#{attempt} AND migration_claim_id=#{claimId}
            """ + MIGRATION_SOURCE_MATCH;

    @Update(COMPLETE_MIGRATION_SQL + MANUAL_ARCHIVE_MATCH)
    int completeManualArchivePage(@Param("scan") Scan scan, @Param("attempt") int attempt, @Param("claimId") String claimId,
                                  @Param("ossUrl") String ossUrl, @Param("fileSize") Long fileSize,
                                  @Param("checksumMd5") String checksumMd5);

    @Update(COMPLETE_MIGRATION_SQL)
    int completeClaimedMigration(@Param("scan") Scan scan,@Param("attempt") int attempt,@Param("claimId") String claimId,
                                 @Param("ossUrl") String ossUrl,@Param("fileSize") Long fileSize,
                                 @Param("checksumMd5") String checksumMd5);

    @Select("SELECT count(*) FROM mr_scan WHERE id=#{scan.id} AND uploadflag<>0 " +
            "AND migration_status='migrated' AND migration_claim_id IS NULL " +
            "AND oss_url=#{ossUrl} AND file_size=#{fileSize} AND checksum_md5=#{checksumMd5} " + MIGRATION_SOURCE_MATCH)
    int confirmCompletedMigration(@Param("scan") Scan scan,@Param("ossUrl") String ossUrl,
                                  @Param("fileSize") Long fileSize,@Param("checksumMd5") String checksumMd5);

    @Select("SELECT * FROM mr_scan WHERE uploadflag != 0 " +
            "AND (oss_url IS NULL OR oss_url = '') AND " + MIGRATION_ELIGIBLE_EXPRESSION +
            " ORDER BY id LIMIT #{limit}")
    List<Scan> findPendingMigration(@Param("limit") int limit);

    @Select("<script>SELECT * FROM mr_scan WHERE uploadflag != 0 " +
            "AND (oss_url IS NULL OR oss_url = '') " +
            "AND id &gt; #{afterId} AND id &lt;= #{maxScanId} " +
            "AND " + MIGRATION_ELIGIBLE_EXPRESSION + " " +
            "<if test='folder != null and folder != \"\"'>AND folder = #{folder} </if>" +
            "ORDER BY id LIMIT #{limit}</script>")
    List<Scan> findPendingMigrationAfterId(@Param("afterId") int afterId,
                                           @Param("maxScanId") int maxScanId,
                                           @Param("folder") String folder,
                                           @Param("limit") int limit);

    @Select("<script>SELECT MAX(id) FROM mr_scan WHERE uploadflag != 0 " +
            "AND (oss_url IS NULL OR oss_url = '') AND " + MIGRATION_ELIGIBLE_EXPRESSION + " " +
            "<if test='folder != null and folder != \"\"'>AND folder = #{folder}</if>" +
            "</script>")
    Integer findMaxPendingMigrationId(@Param("folder") String folder);

    @Select("<script>SELECT COUNT(*) FROM mr_scan WHERE uploadflag != 0 " +
            "AND (oss_url IS NULL OR oss_url = '') AND id &lt;= #{maxScanId} " +
            "AND " + MIGRATION_ELIGIBLE_EXPRESSION + " " +
            "<if test='folder != null and folder != \"\"'>AND folder = #{folder}</if>" +
            "</script>")
    long countEligibleMigrations(@Param("maxScanId") int maxScanId, @Param("folder") String folder);

    // Order the much smaller archive master, not the 30M-row image table.
    // Numeric comparison is restricted to validated master codes and never changes stored codes.
    // Keep the correlated scalar LIMIT 1: a decorrelated EXISTS can hash/scan the entire pending image set before LIMIT 100.
    String ARCHIVE_NUMBER = "(CASE WHEN BTRIM(a.sjh) ~ '^[0-9]+$' THEN BTRIM(a.sjh)::numeric END)";
    @Select("SELECT MAX(id) FROM app.mr_scan")
    @org.apache.ibatis.annotations.Options(useCache=false, flushCache=org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    Integer findMigrationSnapshotMaxId();

    @Select("SELECT a.id::text || ':' || a.sjh FROM app.mr_archive a WHERE LENGTH(BTRIM(a.sjh)) >= 4 " +
        "AND " + ARCHIVE_NUMBER + " IS NOT NULL " +
        "AND (CAST(#{minSjh,jdbcType=VARCHAR} AS numeric) IS NULL OR " + ARCHIVE_NUMBER + " >= CAST(#{minSjh,jdbcType=VARCHAR} AS numeric)) " +
        "AND (CAST(#{maxSjh,jdbcType=VARCHAR} AS numeric) IS NULL OR " + ARCHIVE_NUMBER + " <= CAST(#{maxSjh,jdbcType=VARCHAR} AS numeric)) " +
        "AND (SELECT 1 FROM app.mr_scan s WHERE s.archive_id=a.id AND s.id<=#{maxScanId} " +
        "AND s.uploadflag<>0 AND (s.oss_url IS NULL OR s.oss_url='') AND " + MIGRATION_ELIGIBLE_EXPRESSION +
        " AND app.numeric_code_key(s.sjh)=app.numeric_code_key(a.sjh) LIMIT 1) IS NOT NULL " +
        "ORDER BY " + ARCHIVE_NUMBER + " DESC, a.id DESC LIMIT #{limit}")
    List<String> findArchiveMigrationPlan(@Param("maxScanId") int maxScanId,
        @Param("minSjh") String minSjh, @Param("maxSjh") String maxSjh, @Param("limit") int limit);

    // Keyset scan across the archive master; never revisit a settled book in this session.
    @Select("SELECT a.id::text || ':' || a.sjh FROM app.mr_archive a WHERE LENGTH(BTRIM(a.sjh)) >= 4 " +
        "AND " + ARCHIVE_NUMBER + " IS NOT NULL " +
        "AND (CAST(#{afterSjh,jdbcType=VARCHAR} AS numeric) IS NULL OR (" + ARCHIVE_NUMBER + ",a.id) < (CAST(#{afterSjh,jdbcType=VARCHAR} AS numeric),#{afterArchiveId})) " +
        "AND NOT EXISTS (SELECT 1 FROM app.migration_archive_record h WHERE h.job_id=#{jobId} AND h.archive_id=a.id AND h.retry_round=#{round}) " +
        "AND (SELECT 1 FROM app.mr_scan s WHERE s.archive_id=a.id AND s.id<=#{maxScanId} " +
        "AND s.uploadflag<>0 AND (s.oss_url IS NULL OR s.oss_url='') AND " + MIGRATION_ELIGIBLE_EXPRESSION +
        " AND (#{round}=0 OR (s.migration_status='retry_wait' AND COALESCE(s.migration_attempts,0)<3)) AND app.numeric_code_key(s.sjh)=app.numeric_code_key(a.sjh) LIMIT 1) IS NOT NULL " +
        "ORDER BY " + ARCHIVE_NUMBER + " DESC,a.id DESC LIMIT #{limit}")
    @org.apache.ibatis.annotations.Options(useCache=false, flushCache=org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    List<String> findAutomaticArchivePlan(@Param("jobId") long jobId, @Param("maxScanId") int maxScanId, @Param("round") int round,
        @Param("afterSjh") String afterSjh, @Param("afterArchiveId") long afterArchiveId, @Param("limit") int limit);

    // Existing migration_status index bounds this scan to delayed-retry rows.
    @Select("""
        SELECT MIN(COALESCE(s.migration_next_retry_at,statement_timestamp()))
        FROM app.mr_scan s JOIN app.mr_archive a ON a.id=s.archive_id
        WHERE s.migration_status='retry_wait' AND COALESCE(s.migration_attempts,0)<3
          AND s.id<=#{snapshot} AND s.uploadflag<>0 AND (s.oss_url IS NULL OR s.oss_url='')
          AND LENGTH(BTRIM(s.sjh))>=4 AND BTRIM(s.sjh)~'^[0-9]+$'
          AND LENGTH(BTRIM(a.sjh))>=4 AND BTRIM(a.sjh)~'^[0-9]+$'
          AND app.numeric_code_key(s.sjh)=app.numeric_code_key(a.sjh)
        """)
    @org.apache.ibatis.annotations.Options(useCache=false, flushCache=org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    java.util.Date findNextAutomaticRetry(@Param("snapshot") int snapshot);

    @Select("SELECT sjh FROM app.mr_archive WHERE id=#{archiveId}")
    String findMigrationArchiveSjh(@Param("archiveId") long archiveId);

    @Select("SELECT * FROM app.mr_scan s WHERE s.archive_id=#{archiveId} AND s.id>#{afterId} AND s.id<=#{maxScanId} " +
        "AND s.uploadflag<>0 AND (s.oss_url IS NULL OR s.oss_url='') AND " + MIGRATION_ELIGIBLE_EXPRESSION +
        " AND app.numeric_code_key(s.sjh)=app.numeric_code_key(#{sjh}) " +
        "AND EXISTS (SELECT 1 FROM app.mr_archive a WHERE a.id=s.archive_id AND a.sjh=#{sjh}) " +
        "ORDER BY s.id LIMIT #{limit}")
    List<Scan> findPendingMigrationInArchive(@Param("archiveId") long archiveId,
        @Param("sjh") String sjh, @Param("afterId") int afterId, @Param("maxScanId") int maxScanId, @Param("limit") int limit);

    @Select("""
        SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE NULLIF(BTRIM(oss_url),'') IS NOT NULL) AS migrated
        FROM app.mr_scan WHERE archive_id=#{archiveId} AND id<=#{maxScanId} AND uploadflag<>0
        """)
    Map<String,Object> countArchiveMigrationImages(@Param("archiveId") long archiveId, @Param("maxScanId") int maxScanId);

    @Select("""
        SELECT id,migration_status,migration_error_code,migration_attempts,migration_next_retry_at,sjh
        FROM app.mr_scan WHERE archive_id=#{archiveId} AND id>#{afterId} AND id<=#{maxScanId}
          AND uploadflag<>0 AND (oss_url IS NULL OR oss_url='')
        ORDER BY id LIMIT #{limit}
        """)
    List<Scan> findUnmigratedBookImages(@Param("archiveId") long archiveId,@Param("maxScanId") int maxScanId,
        @Param("afterId") int afterId,@Param("limit") int limit);

    String CLAIM_MIGRATION_SQL = "UPDATE mr_scan SET migration_status = 'migrating', migration_claim_id=#{claimId}, " +
            "migration_attempts = COALESCE(migration_attempts, 0) + 1, " +
            "migration_error_code = NULL, migration_next_retry_at = NULL, migration_updated_at = NOW() " +
            "WHERE id = #{scan.id} AND uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') AND " +
            MIGRATION_ELIGIBLE_EXPRESSION + " AND COALESCE(migration_attempts,0)=COALESCE(#{scan.migrationAttempts,jdbcType=INTEGER},0) " +
            MIGRATION_SOURCE_MATCH;

    @Update(CLAIM_MIGRATION_SQL + MANUAL_ARCHIVE_MATCH)
    int claimManualArchivePage(@Param("scan") Scan scan, @Param("claimId") String claimId);

    @Update(CLAIM_MIGRATION_SQL)
    int markMigrationStarted(@Param("scan") Scan scan,@Param("claimId") String claimId);

    String CURRENT_MIGRATION_CLAIM = " WHERE id=#{scan.id} AND uploadflag<>0 AND (oss_url IS NULL OR oss_url='')" +
            " AND migration_status='migrating' AND migration_claim_id=#{claimId}";

    @Update("UPDATE mr_scan SET migration_status='failed',migration_error_code=#{errorCode}, " +
            "migration_claim_id=NULL,migration_next_retry_at=NULL,migration_updated_at=NOW()" + CURRENT_MIGRATION_CLAIM + MIGRATION_SOURCE_MATCH)
    int markMigrationFailed(@Param("scan") Scan scan,@Param("claimId") String claimId,@Param("errorCode") String errorCode);

    @Update("UPDATE mr_scan SET migration_status='waiting_sjh',migration_error_code='MISSING_SJH', " +
            "migration_claim_id=NULL,migration_next_retry_at=NULL,migration_updated_at=NOW() " +
            "WHERE id=#{id} AND uploadflag<>0 AND (oss_url IS NULL OR oss_url='') AND NOT " + VALID_SJH_EXPRESSION +
            " AND (migration_status IS NULL OR migration_status IN ('not_migrated','waiting_sjh','retry_wait'))")
    int markMigrationWaitingSjh(@Param("id") Integer id);

    @Update("UPDATE mr_scan SET migration_status='retry_wait',migration_error_code=#{errorCode}, " +
            "migration_claim_id=NULL,migration_next_retry_at=#{nextRetryAt},migration_updated_at=NOW()" + CURRENT_MIGRATION_CLAIM + MIGRATION_SOURCE_MATCH)
    int markMigrationRetryWait(@Param("scan") Scan scan,@Param("claimId") String claimId,
                               @Param("errorCode") String errorCode,@Param("nextRetryAt") Date nextRetryAt);

    // A source change invalidates this claim without classifying the new source as failed.
    @Update("UPDATE mr_scan SET migration_status='retry_wait',migration_error_code='SOURCE_CHANGED', " +
            "migration_claim_id=NULL,migration_attempts=0,migration_next_retry_at=NOW(),migration_updated_at=NOW()" +
            CURRENT_MIGRATION_CLAIM + " AND NOT (TRUE " + MIGRATION_SOURCE_MATCH + ")")
    int releaseChangedMigration(@Param("scan") Scan scan,@Param("claimId") String claimId);

    @Update("UPDATE mr_scan SET migration_status='retry_wait',migration_error_code='APPLICATION_RESTART', " +
            "migration_claim_id=NULL,migration_next_retry_at=NOW(),migration_updated_at=NOW() " +
            "WHERE migration_status='migrating' AND (oss_url IS NULL OR oss_url='')")
    int recoverInterruptedMigrations();

    @Update("<script>UPDATE mr_scan SET migration_status = 'not_migrated', migration_attempts = 0, migration_claim_id=NULL, " +
            "migration_error_code = NULL, migration_next_retry_at = NULL, migration_updated_at = NOW() " +
            "WHERE migration_status = 'failed' AND (oss_url IS NULL OR oss_url = '') AND id IN " +
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>" +
            "</script>")
    int resetMigrationFailures(@Param("ids") List<Integer> ids);

    @Select("SELECT COUNT(*) FROM mr_scan WHERE migration_status = #{status}")
    long countByMigrationStatus(@Param("status") String status);

    @Select("SELECT COUNT(*) FROM mr_scan WHERE uploadflag != 0")
    long countTotalUploadedScans();

    @Select("SELECT "
            + "SUM(CASE WHEN uploadflag != 0 THEN 1 ELSE 0 END) AS total, "
            + "SUM(CASE WHEN uploadflag != 0 AND oss_url IS NOT NULL AND oss_url <> '' "
            + "AND migration_status IS DISTINCT FROM 'verified' THEN 1 ELSE 0 END) AS migrated, "
            + "SUM(CASE WHEN uploadflag != 0 AND oss_url IS NOT NULL AND oss_url <> '' "
            + "AND migration_status = 'verified' THEN 1 ELSE 0 END) AS verified, "
            + "SUM(CASE WHEN uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') "
            + "AND migration_status = 'failed' THEN 1 ELSE 0 END) AS failed, "
            + "SUM(CASE WHEN uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') "
            + "AND migration_status = 'retry_wait' THEN 1 ELSE 0 END) AS retry_wait, "
            + "SUM(CASE WHEN uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') "
            + "AND migration_status = 'migrating' THEN 1 ELSE 0 END) AS migrating, "
            + "SUM(CASE WHEN uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') AND NOT "
            + VALID_SJH_EXPRESSION + " THEN 1 ELSE 0 END) AS waiting_sjh, "
            + "SUM(CASE WHEN uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') AND "
            + MIGRATION_ELIGIBLE_EXPRESSION + " THEN 1 ELSE 0 END) AS pending "
            + "FROM mr_scan")
    Map<String, Object> countMigrationStats();

    @Select("SELECT folder, COUNT(*) AS cnt FROM mr_scan "
            + "WHERE uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') AND "
            + MIGRATION_ELIGIBLE_EXPRESSION + " "
            + "GROUP BY folder ORDER BY folder")
    List<Map<String, Object>> findPendingFolders();

    @Select("SELECT * FROM mr_scan WHERE folder = #{folder} "
            + "AND uploadflag != 0 AND (oss_url IS NULL OR oss_url = '') AND "
            + MIGRATION_ELIGIBLE_EXPRESSION + " "
            + "ORDER BY id LIMIT #{limit}")
    List<Scan> findPendingByFolder(@Param("folder") String folder, @Param("limit") int limit);
}
