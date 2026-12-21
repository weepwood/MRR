package com.zjcxph.imgapi.service;

import com.zjcxph.imgapi.dto.resp.DataExchangeImportResult;
import com.zjcxph.imgapi.service.importer.ArchiveImportClaimCheck;
import com.zjcxph.imgapi.service.importer.ArchiveImportMasterWriter;
import com.zjcxph.imgapi.service.importer.DataExchangeImportSupport;
import com.zjcxph.imgapi.service.importer.TabularImportFileReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.cache.CacheManager;
import com.zjcxph.imgapi.config.ScanQueryCacheInvalidation;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import com.zjcxph.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class ArchiveBoxDataExchangeService {

    public static final String DATASET = "MR_ARCHIVE_BOX_RECORD";
    public static final List<String> TEMPLATE_HEADERS = List.of(
            "bah",
            "sjh",
            "box_no",
            "expected_box_no",
            "status",
            "remark"
    );

    private static final long MAX_FILE_SIZE = 20L * 1024L * 1024L;
    private static final int MAX_ROWS = 100_000;
    private static final int JDBC_BATCH_SIZE = 1_000;
    private static final String STATUS_MISSING = "MISSING";
    private static final Set<String> REQUIRED_HEADERS = new LinkedHashSet<>(TEMPLATE_HEADERS);
    private static final Set<String> SUPPORTED_STATUSES = Set.of(
            "NORMAL",
            STATUS_MISSING,
            "MISPLACED",
            "CONFLICT",
            "OTHER"
    );

    private final JdbcTemplate jdbcTemplate;
    private final TabularImportFileReader fileReader;
    private final MedicalAccess medicalAccess;
    private final CacheManager cacheManager;

    public ArchiveBoxDataExchangeService(
            JdbcTemplate jdbcTemplate,
            TabularImportFileReader fileReader,
            MedicalAccess medicalAccess,
            CacheManager cacheManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileReader = fileReader;
        this.medicalAccess = medicalAccess;
        this.cacheManager = cacheManager;
    }

    @Transactional(rollbackFor = Exception.class)
    public DataExchangeImportResult importArchiveBoxes(MultipartFile file, boolean dryRun) throws IOException {
        TabularImportFileReader.ParsedTable parsed = fileReader.read(file, MAX_FILE_SIZE, MAX_ROWS);
        DataExchangeImportSupport.ErrorCollector errors = new DataExchangeImportSupport.ErrorCollector();
        var report = new DataExchangeImportSupport.ImportReport(
                DATASET, fileReader.safeFileName(file == null ? null : file.getOriginalFilename()),
                parsed.encoding(), dryRun, errors);
        List<String> headers = DataExchangeImportSupport.validateHeaders(
                parsed.headers(),
                REQUIRED_HEADERS,
                Set.of(),
                "档案装箱模板",
                errors
        );
        if (errors.hasErrors()) {
            return report.rejected(0, 0, 0);
        }

        Map<String, ArchiveBoxImportRow> uniqueRows = new LinkedHashMap<>();
        List<ArchiveImportClaimCheck.Claim> identityClaims = new ArrayList<>();
        int totalRows = 0;
        int fileDuplicateRows = 0;

        for (TabularImportFileReader.SourceRow sourceRow : parsed.rows()) {
            if (DataExchangeImportSupport.isBlankRow(sourceRow.values())) {
                continue;
            }
            totalRows++;
            Map<String, String> values = DataExchangeImportSupport.toValueMap(
                    headers,
                    sourceRow.values(),
                    Set.of()
            );
            BoxData row = normalizeRow(sourceRow.rowNumber(), values, errors);
            if (row == null) {
                continue;
            }
            identityClaims.add(new ArchiveImportClaimCheck.Claim(sourceRow.rowNumber(), row.bah(), row.sjh()));

            // 业务键决定冲突范围，完整字段决定是否重复。首行的行号和顺序只用于暂存及报错。
            String key = row.recordKey();
            ArchiveBoxImportRow existing = uniqueRows.putIfAbsent(key,
                    new ArchiveBoxImportRow(uniqueRows.size() + 1, sourceRow.rowNumber(), row));
            if (existing == null) {
                continue;
            }
            if (existing.data().equals(row)) {
                fileDuplicateRows++;
            } else {
                errors.add(
                        sourceRow.rowNumber(),
                        row.sjh() == null ? "bah" : "sjh",
                        "同一病案在文件中存在多组不同装箱数据",
                        ""
                );
            }
        }

        if (!errors.hasErrors()) {
            ArchiveImportClaimCheck.validate(identityClaims, errors);
        }
        if (errors.hasErrors()) {
            return report.rejected(totalRows, uniqueRows.size(), fileDuplicateRows);
        }

        ImportOutcome outcome = stageAndImport(new ArrayList<>(uniqueRows.values()), dryRun, errors);
        if (errors.hasErrors()) {
            return report.rejected(totalRows, uniqueRows.size(), fileDuplicateRows);
        }
        // Existing import triggers/upserts can change master identity even when
        // no scan row was directly written. Never evict before commit.
        if (!dryRun && !uniqueRows.isEmpty()) {
            ScanQueryCacheInvalidation.afterCommit(cacheManager);
        }
        return report.accepted(totalRows, uniqueRows.size(), outcome.insertedRows(), outcome.updatedRows(),
                fileDuplicateRows);
    }

    private BoxData normalizeRow(
            int rowNumber,
            Map<String, String> values,
            DataExchangeImportSupport.ErrorCollector errors
    ) {
        int before = errors.size();
        String rawBah = DataExchangeImportSupport.normalizeText(values.get("bah"));
        String rawSjh = DataExchangeImportSupport.normalizeText(values.get("sjh"));
        String bah = DataExchangeImportSupport.normalizeMedicalRecordCode(rawBah);
        String sjh = DataExchangeImportSupport.normalizeMedicalRecordCode(rawSjh);
        String boxNo = DataExchangeImportSupport.normalizeText(values.get("box_no"));
        String expectedBoxNo = DataExchangeImportSupport.normalizeText(values.get("expected_box_no"));
        String status = normalizeStatus(values.get("status"));
        String remark = DataExchangeImportSupport.normalizeText(values.get("remark"));

        DataExchangeImportSupport.validateIdentifier(rowNumber, "bah", rawBah, errors);
        DataExchangeImportSupport.validateIdentifier(rowNumber, "sjh", rawSjh, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "box_no", boxNo, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "expected_box_no", expectedBoxNo, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "remark", remark, errors);

        if (bah == null && sjh == null) {
            errors.add(rowNumber, "bah/sjh", "病案号与上架号不能同时为空", "");
        }
        if (sjh == null && DataExchangeImportSupport.isHighNumericBah(rawBah)) {
            errors.add(rowNumber, "sjh", "病案号达到 10000000 时必须同时提供上架号", rawBah);
        }
        if (!SUPPORTED_STATUSES.contains(status)) {
            errors.add(rowNumber, "status", "不支持的装箱状态", status);
        }
        if (!STATUS_MISSING.equals(status) && boxNo == null) {
            errors.add(rowNumber, "box_no", "除 MISSING 外，实际箱号不能为空", "");
        }

        if (errors.size() > before) {
            return null;
        }
        return new BoxData(bah, sjh, boxNo, expectedBoxNo, status, remark);
    }

    private String normalizeStatus(String value) {
        String normalized = DataExchangeImportSupport.normalizeText(value);
        if (normalized == null) {
            return "NORMAL";
        }
        return switch (normalized) {
            case "正常" -> "NORMAL";
            case "缺失" -> STATUS_MISSING;
            case "存放在其他箱子" -> "MISPLACED";
            case "正常(箱号冲突)", "正常（箱号冲突）" -> "CONFLICT";
            default -> normalized.toUpperCase(Locale.ROOT);
        };
    }

    private ImportOutcome stageAndImport(
            List<ArchiveBoxImportRow> rows,
            boolean dryRun,
            DataExchangeImportSupport.ErrorCollector errors
    ) {
        if (rows.isEmpty()) {
            return new ImportOutcome(0, 0);
        }

        jdbcTemplate.execute("select pg_advisory_xact_lock(hashtext('mrr.archive.box.import'))");
        jdbcTemplate.execute("drop table if exists pg_temp.mrr_archive_box_import_stage");
        jdbcTemplate.execute("""
                create temporary table mrr_archive_box_import_stage (
                    seq integer not null,
                    source_row integer not null,
                    bah text,
                    sjh text,
                    box_no text,
                    expected_box_no text,
                    status text,
                    remark text,
                    archive_id bigint
                ) on commit drop
                """);

        jdbcTemplate.batchUpdate(
                """
                        insert into pg_temp.mrr_archive_box_import_stage
                        (seq, source_row, bah, sjh, box_no, expected_box_no, status, remark)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                rows,
                JDBC_BATCH_SIZE,
                this::bindRow
        );
        ArchiveImportClaimCheck.validateExisting(jdbcTemplate, ArchiveImportClaimCheck.Stage.BOX, dryRun, errors);

        jdbcTemplate.query("""
                select source_row, bah
                from pg_temp.mrr_archive_box_import_stage
                where sjh is null and archive_id is null
                order by seq
                """, (RowCallbackHandler) resultSet -> errors.add(
                resultSet.getInt("source_row"),
                "bah",
                "病案号无法唯一关联到病案主档，请先导入统计数据或补充上架号",
                resultSet.getString("bah")
        ));
        // 按病案号和按上架号提交的不同文件键，可能在解析后指向同一主档。
        // 排除尚未建档的空值，避免把不同的新上架号误报为同一目标。
        jdbcTemplate.query("""
                select source_row from (
                    select source_row, count(*) over (partition by archive_id) as matches
                    from pg_temp.mrr_archive_box_import_stage
                    where archive_id is not null
                ) resolved
                where matches > 1
                order by source_row
                """, (RowCallbackHandler) row -> errors.add(
                row.getInt("source_row"), "bah/sjh", "文件中多条装箱记录指向同一主档，请核实来源", ""
        ));
        jdbcTemplate.query("""
                select s.source_row, s.sjh
                from pg_temp.mrr_archive_box_import_stage s
                where (
                      select count(*)
                      from mr_archive_box_record t
                      where t.sjh = s.sjh or t.archive_id = s.archive_id
                  ) > 1
                order by s.seq
                """, (RowCallbackHandler) resultSet -> errors.add(
                resultSet.getInt("source_row"),
                "sjh",
                "上架号或主档命中多条装箱记录，请先处理历史冲突",
                resultSet.getString("sjh")
        ));
        if (errors.hasErrors()) {
            return new ImportOutcome(0, 0);
        }

        int updatedRows = queryCount("""
                select count(*)
                from pg_temp.mrr_archive_box_import_stage s
                where exists (
                    select 1
                    from mr_archive_box_record t
                    where (s.sjh is not null and t.sjh = s.sjh)
                       or (s.archive_id is not null and t.archive_id = s.archive_id)
                )
                """);
        int insertedRows = rows.size() - updatedRows;

        if (!dryRun) {
            // Parsing and temporary staging stay outside the authorization fence.
            medicalAccess.requireCurrentWrite("record:edit");
            ArchiveImportMasterWriter.bind(jdbcTemplate, ArchiveImportClaimCheck.Stage.BOX);

            int changed = jdbcTemplate.update("""
                    update mr_archive_box_record t
                    set archive_id = s.archive_id,
                        box_no = s.box_no,
                        expected_box_no = s.expected_box_no,
                        status = s.status,
                        remark = s.remark,
                        updated_at = current_timestamp
                    from pg_temp.mrr_archive_box_import_stage s
                    where (t.sjh = s.sjh or t.archive_id = s.archive_id)
                      and t.sjh is not distinct from s.sjh
                      and t.bah is not distinct from s.bah
                      and (t.archive_id is null or t.archive_id = s.archive_id)
                    """);
            ArchiveImportClaimCheck.requireExpectedWrites(updatedRows, changed);
            int inserted = jdbcTemplate.update("""
                    insert into mr_archive_box_record
                    (archive_id, bah, sjh, box_no, expected_box_no, status, remark)
                    select s.archive_id,
                           s.bah,
                           s.sjh,
                           s.box_no,
                           s.expected_box_no,
                           s.status,
                           s.remark
                    from pg_temp.mrr_archive_box_import_stage s
                    where s.archive_id is not null
                      and not exists (
                          select 1
                          from mr_archive_box_record t
                          where t.archive_id = s.archive_id
                             or (s.sjh is not null and t.sjh = s.sjh)
                      )
                    order by s.seq
                    """);
            ArchiveImportClaimCheck.requireExpectedWrites(insertedRows, inserted);
        }

        return new ImportOutcome(insertedRows, updatedRows);
    }

    private void bindRow(PreparedStatement statement, ArchiveBoxImportRow row) throws SQLException {
        statement.setInt(1, row.sequence());
        statement.setInt(2, row.sourceRow());
        BoxData data = row.data();
        statement.setString(3, data.bah());
        statement.setString(4, data.sjh());
        statement.setString(5, data.boxNo());
        statement.setString(6, data.expectedBoxNo());
        statement.setString(7, data.status());
        statement.setString(8, data.remark());
    }

    private int queryCount(String sql) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private record ImportOutcome(int insertedRows, int updatedRows) {
    }

    private record ArchiveBoxImportRow(int sequence, int sourceRow, BoxData data) {}

    private record BoxData(String bah, String sjh, String boxNo, String expectedBoxNo,
                           String status, String remark) {
        String recordKey() {
            return sjh == null ? "BAH:" + bah : "SJH:" + sjh;
        }
    }
}
