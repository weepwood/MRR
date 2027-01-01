package com.weepwood.imgapi.service;

import com.weepwood.imgapi.config.ScanQueryCacheInvalidation;
import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.service.importer.ArchiveImportClaimCheck;
import com.weepwood.imgapi.service.importer.ArchiveImportMasterWriter;
import com.weepwood.imgapi.service.importer.DataExchangeImportSupport;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class ScanDataExchangeService {

    public static final String DATASET = "MR_SCAN";
    public static final List<String> TEMPLATE_HEADERS = List.of(
            "sjh",
            "bah",
            "brxh",
            "folder",
            "filename",
            "btype",
            "filesize"
    );

    private static final long MAX_FILE_SIZE = 50L * 1024L * 1024L;
    private static final int MAX_ROWS = 100_000;
    private static final int JDBC_BATCH_SIZE = 1_000;
    private static final Set<String> REQUIRED_HEADERS = new LinkedHashSet<>(TEMPLATE_HEADERS);

    private final JdbcTemplate jdbcTemplate;
    private final TabularImportFileReader fileReader;
    private final MedicalAccess medicalAccess;
    private final CacheManager cacheManager;

    public ScanDataExchangeService(
            JdbcTemplate jdbcTemplate,
            TabularImportFileReader fileReader,
            CacheManager cacheManager,
            MedicalAccess medicalAccess
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileReader = fileReader;
        this.medicalAccess = medicalAccess;
        this.cacheManager = cacheManager;
    }

    @Transactional(rollbackFor = Exception.class)
    public DataExchangeImportResult importScans(MultipartFile file, boolean dryRun) throws IOException {
        TabularImportFileReader.ParsedTable parsed = fileReader.read(file, MAX_FILE_SIZE, MAX_ROWS);
        DataExchangeImportSupport.ErrorCollector errors = new DataExchangeImportSupport.ErrorCollector();
        var report = new DataExchangeImportSupport.ImportReport(
                DATASET, fileReader.safeFileName(file == null ? null : file.getOriginalFilename()),
                parsed.encoding(), dryRun, errors);
        List<String> headers = DataExchangeImportSupport.validateHeaders(
                parsed.headers(),
                REQUIRED_HEADERS,
                Set.of(),
                "扫描记录模板",
                errors
        );
        if (errors.hasErrors()) {
            return report.rejected(0, 0, 0);
        }

        Map<ScanPath, ScanImportRow> uniqueRows = new LinkedHashMap<>();
        List<ArchiveImportClaimCheck.Claim> identityClaims = new ArrayList<>();
        int totalRows = 0;
        int fileDuplicateRows = 0;

        for (TabularImportFileReader.SourceRow sourceRow : parsed.rows()) {
            if (DataExchangeImportSupport.isBlankRow(sourceRow.values())) {
                continue;
            }
            totalRows++;
            String columnError = sourceRow.columnCountError(headers.size());
            if (columnError != null) {
                errors.add(sourceRow.rowNumber(), "row", columnError, "");
                continue;
            }
            Map<String, String> values = DataExchangeImportSupport.toValueMap(
                    headers,
                    sourceRow.values(),
                    Set.of()
            );
            ScanData row = normalizeRow(sourceRow.rowNumber(), values, errors);
            if (row == null) {
                continue;
            }
            identityClaims.add(new ArchiveImportClaimCheck.Claim(sourceRow.rowNumber(), row.bah(), row.sjh()));

            // 业务键决定冲突范围，完整字段决定是否重复。首行的行号和顺序只用于暂存及报错。
            ScanPath key = new ScanPath(row.folder(), row.filename());
            ScanImportRow existing = uniqueRows.putIfAbsent(key,
                    new ScanImportRow(uniqueRows.size() + 1, sourceRow.rowNumber(), row));
            if (existing == null) {
                continue;
            }
            if (existing.data().equals(row)) {
                fileDuplicateRows++;
            } else {
                errors.add(
                        sourceRow.rowNumber(),
                        "folder/filename",
                        "同一目录和文件名在文件中对应多组不同扫描数据",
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
        if (!dryRun) {
            ScanQueryCacheInvalidation.afterCommit(cacheManager);
        }
        return report.accepted(totalRows, uniqueRows.size(), outcome.insertedRows(), outcome.updatedRows(),
                fileDuplicateRows + outcome.databaseDuplicateRows());
    }

    private ScanData normalizeRow(
            int rowNumber,
            Map<String, String> values,
            DataExchangeImportSupport.ErrorCollector errors
    ) {
        int before = errors.size();
        String sjh = DataExchangeImportSupport.normalizeMedicalRecordCode(values.get("sjh"));
        String bah = DataExchangeImportSupport.normalizeMedicalRecordCode(values.get("bah"));
        String brxh = DataExchangeImportSupport.normalizeText(values.get("brxh"));
        String folder = DataExchangeImportSupport.normalizeText(values.get("folder"));
        String filename = DataExchangeImportSupport.normalizeText(values.get("filename"));
        Integer btype = DataExchangeImportSupport.parseNonNegativeInteger(
                rowNumber,
                "btype",
                values.get("btype"),
                errors
        );
        Long fileSize = DataExchangeImportSupport.parseNonNegativeLong(
                rowNumber,
                "filesize",
                values.get("filesize"),
                errors
        );

        DataExchangeImportSupport.validateIdentifier(rowNumber, "sjh", sjh, errors);
        DataExchangeImportSupport.validateIdentifier(rowNumber, "bah", bah, errors);
        DataExchangeImportSupport.validateIdentifier(rowNumber, "brxh", brxh, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "folder", folder, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "filename", filename, errors);

        if (bah == null && sjh == null) {
            errors.add(rowNumber, "bah/sjh", "病案号与上架号不能同时为空", "");
        }
        if (sjh == null && DataExchangeImportSupport.isHighNumericBah(bah)) {
            errors.add(rowNumber, "sjh", "病案号达到 10000000 时必须同时提供上架号", bah);
        }
        if (folder == null) {
            errors.add(rowNumber, "folder", "原始图片目录不能为空", "");
        }
        if (filename == null) {
            errors.add(rowNumber, "filename", "图片文件名不能为空", "");
        }
        if (btype != null && btype > 15) {
            errors.add(rowNumber, "btype", "图片类型必须位于 0 到 15", String.valueOf(btype));
        }

        if (errors.size() > before) {
            return null;
        }
        return new ScanData(sjh, bah, brxh, folder, filename, btype, fileSize);
    }

    private ImportOutcome stageAndImport(
            List<ScanImportRow> rows,
            boolean dryRun,
            DataExchangeImportSupport.ErrorCollector errors
    ) {
        if (rows.isEmpty()) {
            return new ImportOutcome(0, 0, 0);
        }

        jdbcTemplate.execute("select pg_advisory_xact_lock(hashtext('mrr.scan.import'))");
        jdbcTemplate.execute("drop table if exists pg_temp.mrr_scan_import_stage");
        jdbcTemplate.execute("""
                create temporary table mrr_scan_import_stage (
                    seq integer not null,
                    source_row integer not null,
                    sjh text,
                    bah text,
                    brxh text,
                    folder text not null,
                    filename text not null,
                    btype integer,
                    file_size bigint,
                    archive_id bigint
                ) on commit drop
                """);

        jdbcTemplate.batchUpdate(
                """
                        insert into pg_temp.mrr_scan_import_stage
                        (seq, source_row, sjh, bah, brxh, folder, filename, btype, file_size)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                rows,
                JDBC_BATCH_SIZE,
                this::bindRow
        );
        ArchiveImportClaimCheck.validateExisting(jdbcTemplate, ArchiveImportClaimCheck.Stage.SCAN, dryRun, errors);

        jdbcTemplate.query("""
                select source_row, bah
                from pg_temp.mrr_scan_import_stage
                where sjh is null and archive_id is null
                order by seq
                """, (RowCallbackHandler) resultSet -> errors.add(
                resultSet.getInt("source_row"),
                "bah",
                "病案号无法唯一关联到病案主档，请先导入统计数据或补充上架号",
                resultSet.getString("bah")
        ));
        if (errors.hasErrors()) {
            return new ImportOutcome(0, 0, 0);
        }

        // 与人工分类保持相同锁序。文件解析及暂存均在写入授权锁外完成。
        if (!dryRun) medicalAccess.requireCurrentWrite("record:edit");
        ImportOutcome outcome = inspectTargets(rows.size(), dryRun, errors);
        if (dryRun || errors.hasErrors()) return outcome;

        ArchiveImportMasterWriter.bind(jdbcTemplate, ArchiveImportClaimCheck.Stage.SCAN);

        int changed = jdbcTemplate.update("""
                update mr_scan t
                set brxh = s.brxh,
                    file_size = coalesce(s.file_size, t.file_size),
                    archive_id = s.archive_id
                from pg_temp.mrr_scan_import_stage s
                where t.uploadflag <> 0
                  and t.folder = s.folder
                  and t.filename = s.filename
                  and t.sjh is not distinct from s.sjh
                  and t.bah is not distinct from s.bah
                  and (t.archive_id is null or t.archive_id = s.archive_id)
                  and (
                      t.brxh is distinct from s.brxh
                      or (s.file_size is not null and t.file_size is distinct from s.file_size)
                      or t.archive_id is distinct from s.archive_id
                  )
                """);

        ArchiveImportClaimCheck.requireExpectedWrites(outcome.updatedRows(), changed);
        int inserted = jdbcTemplate.update("""
                insert into mr_scan
                (sjh, bah, brxh, folder, filename, btype, file_size,
                 uploadflag, migration_status, archive_id)
                select s.sjh,
                       s.bah,
                       s.brxh,
                       s.folder,
                       s.filename,
                       coalesce(s.btype, 0),
                       s.file_size,
                       1,
                       'not_migrated',
                       s.archive_id
                from pg_temp.mrr_scan_import_stage s
                where not exists (
                    select 1
                    from mr_scan t
                    where t.folder = s.folder
                      and t.filename = s.filename
                )
                order by s.seq
                """);
        ArchiveImportClaimCheck.requireExpectedWrites(outcome.insertedRows(), inserted);
        return outcome;
    }

    /**
     * 只按暂存路径寻找目标。正式提交按 ID 锁定命中的行，直到完成主档绑定与写入。
     * 同一次读取计算冲突和去重数，预检不锁业务行。已有影像永远不经此入口改类。
     */
    private ImportOutcome inspectTargets(int total, boolean dryRun, DataExchangeImportSupport.ErrorCollector errors) {
        String lock = dryRun ? "" : "order by t.id for no key update of t";
        return jdbcTemplate.query("""
                with targets as materialized (
                    select s.source_row,
                           t.uploadflag is null or t.uploadflag = 0 as inactive,
                           s.btype is not null and t.btype is distinct from s.btype as type_conflict,
                           s.file_size is not null and t.file_size is distinct from s.file_size
                             and (coalesce(t.migration_status, 'not_migrated') not in
                                     ('not_migrated', 'waiting_sjh', 'retry_wait', 'failed')
                                  or t.migration_claim_id is not null or t.migrated_at is not null
                                  or nullif(t.oss_url, '') is not null
                                  or nullif(t.checksum_md5, '') is not null) as size_conflict,
                           t.sjh is not distinct from s.sjh
                             and t.bah is not distinct from s.bah
                             and t.brxh is not distinct from s.brxh
                             and (s.file_size is null or t.file_size is not distinct from s.file_size)
                             and t.archive_id = s.archive_id as unchanged
                    from pg_temp.mrr_scan_import_stage s
                    join mr_scan t on t.folder = s.folder and t.filename = s.filename
                    %s
                )
                select source_row, count(*) as matches, bool_or(inactive) as inactive,
                       bool_or(type_conflict) as type_conflict, bool_or(size_conflict) as size_conflict,
                       bool_and(unchanged) as unchanged
                from targets group by source_row order by source_row
                """.formatted(lock), rs -> {
            int existing = 0;
            int duplicates = 0;
            while (rs.next()) {
                int row = rs.getInt("source_row");
                existing++;
                if (rs.getLong("matches") > 1) {
                    errors.add(row, "folder/filename", "数据库中同一目录和文件名存在多条扫描记录，请先处理历史冲突", "");
                } else if (rs.getBoolean("inactive")) {
                    errors.add(row, "folder/filename", "目标扫描已停用或状态未知，请先核实来源", "");
                } else {
                    if (rs.getBoolean("type_conflict")) {
                        errors.add(row, "btype", "已有影像类型不同，请留空保留原类型或通过正式分类流程更正", "");
                    }
                    if (rs.getBoolean("size_conflict")) {
                        errors.add(row, "filesize", "迁移中或已有存储校验依据，文件大小不同，请核实来源后再导入", "");
                    }
                    if (rs.getBoolean("unchanged")) duplicates++;
                }
            }
            return new ImportOutcome(total - existing, existing - duplicates, duplicates);
        });
    }

    private void bindRow(PreparedStatement statement, ScanImportRow row) throws SQLException {
        statement.setInt(1, row.sequence());
        statement.setInt(2, row.sourceRow());
        ScanData data = row.data();
        statement.setString(3, data.sjh());
        statement.setString(4, data.bah());
        statement.setString(5, data.brxh());
        statement.setString(6, data.folder());
        statement.setString(7, data.filename());
        statement.setObject(8, data.btype());
        statement.setObject(9, data.fileSize());
    }

    private record ImportOutcome(int insertedRows, int updatedRows, int databaseDuplicateRows) {
    }

    private record ScanImportRow(int sequence, int sourceRow, ScanData data) {}

    private record ScanPath(String folder, String filename) {}

    private record ScanData(String sjh, String bah, String brxh, String folder, String filename,
                            Integer btype, Long fileSize) {}
}
