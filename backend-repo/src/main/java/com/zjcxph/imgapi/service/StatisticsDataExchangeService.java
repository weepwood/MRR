package com.zjcxph.imgapi.service;

import com.zjcxph.imgapi.dto.resp.DataExchangeImportResult;
import com.zjcxph.imgapi.service.importer.ArchiveImportClaimCheck;
import com.zjcxph.imgapi.service.importer.DataExchangeImportSupport;
import com.zjcxph.imgapi.service.importer.TabularImportFileReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.cache.CacheManager;
import com.zjcxph.imgapi.config.ScanQueryCacheInvalidation;
import org.springframework.stereotype.Service;
import com.zjcxph.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class StatisticsDataExchangeService {

    public static final String DATASET = "MR_STATISTICS";
    public static final List<String> TEMPLATE_HEADERS = List.of(
            "bah",
            "cid",
            "openerno",
            "date",
            "type",
            "pages",
            "sjh",
            "patientname",
            "inpatientdepartment",
            "patientid",
            "dischargedate"
    );

    private static final long MAX_FILE_SIZE = 50L * 1024L * 1024L;
    private static final int MAX_ROWS = 100_000;
    private static final int JDBC_BATCH_SIZE = 1_000;
    private static final Set<String> REQUIRED_HEADERS = new LinkedHashSet<>(TEMPLATE_HEADERS);
    private static final Set<String> IGNORED_HEADERS = Set.of("brxh");

    private final JdbcTemplate jdbcTemplate;
    private final TabularImportFileReader fileReader;
    private final MedicalAccess medicalAccess;
    private final CacheManager cacheManager;

    public StatisticsDataExchangeService(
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
    public DataExchangeImportResult importStatistics(MultipartFile file, boolean dryRun) throws IOException {
        TabularImportFileReader.ParsedTable parsed = fileReader.read(file, MAX_FILE_SIZE, MAX_ROWS);
        DataExchangeImportSupport.ErrorCollector errors = new DataExchangeImportSupport.ErrorCollector();
        List<String> headers = DataExchangeImportSupport.validateHeaders(
                parsed.headers(),
                REQUIRED_HEADERS,
                IGNORED_HEADERS,
                "统计数据模板",
                errors
        );
        if (errors.hasErrors()) {
            return result(file, parsed.encoding(), dryRun, false, 0, 0, 0, 0, 0, errors);
        }

        LinkedHashMap<String, StatisticsImportRow> uniqueRows = new LinkedHashMap<>();
        Map<String, String> sjhFingerprints = new LinkedHashMap<>();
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
                    IGNORED_HEADERS
            );
            StatisticsImportRow row = normalizeRow(sourceRow.rowNumber(), values, errors);
            if (row == null) {
                continue;
            }

            String fingerprint = row.fingerprint();
            if (row.sjh() != null) {
                String existingFingerprint = sjhFingerprints.putIfAbsent(row.sjh(), fingerprint);
                if (existingFingerprint != null && !existingFingerprint.equals(fingerprint)) {
                    errors.add(
                            sourceRow.rowNumber(),
                            "sjh",
                            "同一上架号在文件中对应多组不同数据",
                            row.sjh()
                    );
                    continue;
                }
            }

            if (uniqueRows.containsKey(fingerprint)) {
                fileDuplicateRows++;
            } else {
                uniqueRows.put(fingerprint, row);
            }
        }

        if (!errors.hasErrors()) {
            ArchiveImportClaimCheck.validate(uniqueRows.values().stream()
                    .map(r -> new ArchiveImportClaimCheck.Claim(r.sourceRow(), r.bah(), r.sjh())).toList(), errors);
        }
        if (errors.hasErrors()) {
            return result(
                    file,
                    parsed.encoding(),
                    dryRun,
                    false,
                    totalRows,
                    uniqueRows.size(),
                    0,
                    0,
                    fileDuplicateRows,
                    errors
            );
        }

        ImportOutcome outcome = stageAndImport(new ArrayList<>(uniqueRows.values()), dryRun, errors);
        if (errors.hasErrors()) {
            return result(file, parsed.encoding(), dryRun, false, totalRows, uniqueRows.size(), 0, 0, fileDuplicateRows, errors);
        }
        // Existing import triggers/upserts can change master identity even when
        // no scan row was directly written. Never evict before commit.
        if (!dryRun && !uniqueRows.isEmpty()) {
            ScanQueryCacheInvalidation.afterCommit(cacheManager);
        }
        return result(
                file,
                parsed.encoding(),
                dryRun,
                true,
                totalRows,
                uniqueRows.size(),
                outcome.insertedRows(),
                outcome.updatedRows(),
                fileDuplicateRows + outcome.databaseDuplicateRows(),
                errors
        );
    }

    private StatisticsImportRow normalizeRow(
            int rowNumber,
            Map<String, String> values,
            DataExchangeImportSupport.ErrorCollector errors
    ) {
        int before = errors.size();
        String bah = DataExchangeImportSupport.normalizeText(values.get("bah"));
        String cid = DataExchangeImportSupport.normalizeText(values.get("cid"));
        String openerNo = DataExchangeImportSupport.normalizeText(values.get("openerno"));
        String type = DataExchangeImportSupport.normalizeText(values.get("type"));
        String sjh = DataExchangeImportSupport.normalizeText(values.get("sjh"));
        String patientName = DataExchangeImportSupport.normalizeText(values.get("patientname"));
        String inpatientDepartment = DataExchangeImportSupport.normalizeText(values.get("inpatientdepartment"));
        String patientId = DataExchangeImportSupport.normalizeText(values.get("patientid"));

        DataExchangeImportSupport.validateIdentifier(rowNumber, "bah", bah, errors);
        DataExchangeImportSupport.validateIdentifier(rowNumber, "sjh", sjh, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "cid", cid, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "openerno", openerNo, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "type", type, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "patientname", patientName, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "inpatientdepartment", inpatientDepartment, errors);
        DataExchangeImportSupport.validateLength(rowNumber, "patientid", patientId, errors);

        LocalDate archiveDate = DataExchangeImportSupport.parseDate(
                rowNumber,
                "date",
                values.get("date"),
                errors
        );
        LocalDate dischargeDate = DataExchangeImportSupport.parseDate(
                rowNumber,
                "dischargedate",
                values.get("dischargedate"),
                errors
        );
        Integer pages = DataExchangeImportSupport.parseNonNegativeInteger(
                rowNumber,
                "pages",
                values.get("pages"),
                errors
        );

        if (bah == null && sjh == null) {
            errors.add(rowNumber, "bah/sjh", "病案号与上架号不能同时为空", "");
        }
        if (sjh == null && DataExchangeImportSupport.isHighNumericBah(bah)) {
            errors.add(rowNumber, "sjh", "病案号达到 10000000 时必须同时提供上架号", bah);
        }

        if (errors.size() > before) {
            return null;
        }
        return new StatisticsImportRow(
                rowNumber,
                bah,
                cid,
                openerNo,
                archiveDate,
                type == null ? "未扫描" : type,
                pages,
                sjh,
                patientName,
                inpatientDepartment,
                patientId,
                dischargeDate
        );
    }

    // The legacy trigger republishes all non-null fields, even on a one-column edit.
    // Lock registrations before masters in stable order. Preview only writes the temp table.
    private int checkStatisticsProjection(boolean dryRun, DataExchangeImportSupport.ErrorCollector errors) {
        int unchanged = jdbcTemplate.update("""
                with matched as materialized (
                    select s.source_row,
                           row(t.bah,t.cid,t.openerno,t.date,t.type,t.pages,
                               t.patientname,t.inpatientdepartment,t.patientid,t.dischargedate)
                           is not distinct from
                           row(s.bah,s.cid,s.openerno,to_char(s.archive_date,'YYYY-MM-DD'),s.archive_type,
                               s.pages,s.patientname,s.inpatientdepartment,s.patientid,to_char(s.dischargedate,'YYYY-MM-DD'))
                           as replay
                    from pg_temp.mrr_statistics_import_stage s
                    join app.mr_statistics t on t.sjh=s.sjh
                    %s
                )
                update pg_temp.mrr_statistics_import_stage s set unchanged=true
                from matched m where m.replay and m.source_row=s.source_row
                """.formatted(dryRun ? "" : "order by t.id for update of t"));

        // A null input leaves the master untouched (COALESCE). Replacing a populated
        // value requires the previous registration to agree with the master.
        jdbcTemplate.query("""
                with checked as materialized (
                    select s.source_row, (
                        (s.patientid <> a.patient_id and nullif(btrim(t.patientid),'') is distinct from a.patient_id)
                        or (s.patientname <> a.patient_name and nullif(btrim(t.patientname),'') is distinct from a.patient_name)
                        or (s.inpatientdepartment <> a.inpatient_department
                            and nullif(btrim(t.inpatientdepartment),'') is distinct from a.inpatient_department)
                        or (s.cid <> a.device_id and nullif(btrim(t.cid),'') is distinct from a.device_id)
                        or (s.openerno <> a.operator_no and nullif(btrim(t.openerno),'') is distinct from a.operator_no)
                        or (s.archive_type <> a.archive_type and nullif(btrim(t.type),'') is distinct from a.archive_type)
                        or (s.archive_date <> a.archive_date and app.try_parse_date(t.date) is distinct from a.archive_date)
                        or (s.dischargedate <> a.discharge_date
                            and app.try_parse_date(t.dischargedate) is distinct from a.discharge_date)
                        or (s.pages <> a.page_count and t.pages is distinct from a.page_count)
                    ) as conflict
                    from pg_temp.mrr_statistics_import_stage s
                    join app.mr_archive a on a.sjh=s.sjh
                    left join app.mr_statistics t on t.sjh=s.sjh
                    where not s.unchanged
                    %s
                )
                select source_row from checked where conflict order by source_row
                """.formatted(dryRun ? "" : "order by a.id for update of a"),
                (org.springframework.jdbc.core.RowCallbackHandler) row ->
                        errors.add(row.getInt(1), "sjh", "统计同步将覆盖主档已有差异，请先核实登记来源", ""));
        return unchanged;
    }

    private ImportOutcome stageAndImport(List<StatisticsImportRow> rows, boolean dryRun, DataExchangeImportSupport.ErrorCollector errors) {
        if (rows.isEmpty()) {
            return new ImportOutcome(0, 0, 0);
        }

        jdbcTemplate.execute("select pg_advisory_xact_lock(hashtext('mrr.statistics.import'))");
        jdbcTemplate.execute("drop table if exists pg_temp.mrr_statistics_import_stage");
        jdbcTemplate.execute("""
                create temporary table mrr_statistics_import_stage (
                    source_row integer not null,
                    existing_anchor boolean not null default false,
                    unchanged boolean not null default false,
                    bah text,
                    cid text,
                    openerno text,
                    archive_date date,
                    archive_type text,
                    pages integer,
                    sjh text,
                    patientname text,
                    inpatientdepartment text,
                    patientid text,
                    dischargedate date
                ) on commit drop
                """);

        jdbcTemplate.batchUpdate(
                """
                        insert into pg_temp.mrr_statistics_import_stage
                        (source_row, bah, cid, openerno, archive_date, archive_type, pages, sjh,
                         patientname, inpatientdepartment, patientid, dischargedate)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                rows,
                JDBC_BATCH_SIZE,
                this::bindRow
        );
        jdbcTemplate.update("""
                update pg_temp.mrr_statistics_import_stage
                set bah = app.normalize_medical_record_code(bah),
                    sjh = app.normalize_medical_record_code(sjh)
                """);

        ArchiveImportClaimCheck.validateExisting(jdbcTemplate, ArchiveImportClaimCheck.Stage.STATISTICS, dryRun, errors);
        if (errors.hasErrors()) return new ImportOutcome(0, 0, 0);
        int updatedRows = queryCount("""
                select count(*)
                from pg_temp.mrr_statistics_import_stage s
                where s.sjh is not null
                  and exists (
                      select 1 from mr_statistics t where t.sjh = s.sjh
                  )
                """);
        int databaseDuplicates = jdbcTemplate.update("""
                update pg_temp.mrr_statistics_import_stage s set existing_anchor=true
                where s.sjh is null
                  and exists (
                      select 1
                      from mr_statistics t
                      where t.sjh is null
                        and t.bah is not distinct from s.bah
                        and t.cid is not distinct from s.cid
                        and t.openerno is not distinct from s.openerno
                        and app.try_parse_date(t.date) is not distinct from s.archive_date
                        and coalesce(nullif(btrim(t.type), ''), '未扫描') is not distinct from s.archive_type
                        and t.pages is not distinct from s.pages
                        and t.patientname is not distinct from s.patientname
                        and t.inpatientdepartment is not distinct from s.inpatientdepartment
                        and t.patientid is not distinct from s.patientid
                        and app.try_parse_date(t.dischargedate) is not distinct from s.dischargedate
                  )
                """);
        // Only a byte-for-byte equivalent normalized registration is a replay. A new
        // anchor must never create a second master for an existing effective shelf.
        jdbcTemplate.query("""
                WITH pending AS (
                    SELECT source_row,bah,count(*) OVER (PARTITION BY app.numeric_code_key(bah)) AS claims
                    FROM pg_temp.mrr_statistics_import_stage
                    WHERE sjh IS NULL AND NOT existing_anchor
                )
                SELECT p.source_row FROM pending p
                CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,NULL) r
                WHERE p.claims>1 OR r.resolution_state<>'NO_MATCH'
                ORDER BY p.source_row
                """, (org.springframework.jdbc.core.RowCallbackHandler) row ->
                errors.add(row.getInt(1), "bah", "无上架号登记存在重复或身份冲突，请先核实主档", ""));
        if (errors.hasErrors()) return new ImportOutcome(0, 0, 0);
        int insertedRows = rows.size() - updatedRows - databaseDuplicates;

        if (!dryRun) {
            medicalAccess.requireCurrentWrite("record:edit");
        }
        int unchanged = checkStatisticsProjection(dryRun, errors);
        if (errors.hasErrors()) return new ImportOutcome(0, 0, 0);

        if (!dryRun) {
            int changed = jdbcTemplate.update("""
                    update mr_statistics t
                    set bah = s.bah,
                        cid = s.cid,
                        openerno = s.openerno,
                        date = case when s.archive_date is null then null else to_char(s.archive_date, 'YYYY-MM-DD') end,
                        type = s.archive_type,
                        pages = s.pages,
                        patientname = s.patientname,
                        inpatientdepartment = s.inpatientdepartment,
                        patientid = s.patientid,
                        dischargedate = case when s.dischargedate is null then null else to_char(s.dischargedate, 'YYYY-MM-DD') end
                    from pg_temp.mrr_statistics_import_stage s
                    where s.sjh is not null and not s.unchanged
                      and t.sjh = s.sjh
                      and t.bah is not distinct from s.bah
                      and (t.archive_id is null or exists (
                          select 1 from app.mr_archive a where a.id=t.archive_id
                            and a.sjh=s.sjh and a.bah is not distinct from s.bah
                      ))
                    """);
            ArchiveImportClaimCheck.requireExpectedWrites(updatedRows - unchanged, changed);

            int inserted = jdbcTemplate.update("""
                    insert into mr_statistics
                    (bah, cid, openerno, date, type, pages, sjh,
                     patientname, inpatientdepartment, patientid, dischargedate)
                    select s.bah,
                           s.cid,
                           s.openerno,
                           case when s.archive_date is null then null else to_char(s.archive_date, 'YYYY-MM-DD') end,
                           s.archive_type,
                           s.pages,
                           s.sjh,
                           s.patientname,
                           s.inpatientdepartment,
                           s.patientid,
                           case when s.dischargedate is null then null else to_char(s.dischargedate, 'YYYY-MM-DD') end
                    from pg_temp.mrr_statistics_import_stage s
                    where (
                        s.sjh is not null
                        and not exists (
                            select 1 from mr_statistics t where t.sjh = s.sjh
                        )
                    ) or (
                        s.sjh is null and not s.existing_anchor
                    )
                    order by s.source_row
                    """);
            ArchiveImportClaimCheck.requireExpectedWrites(insertedRows, inserted);
        }

        return new ImportOutcome(insertedRows, updatedRows, databaseDuplicates);
    }

    private void bindRow(PreparedStatement statement, StatisticsImportRow row) throws SQLException {
        statement.setInt(1, row.sourceRow());
        statement.setString(2, row.bah());
        statement.setString(3, row.cid());
        statement.setString(4, row.openerNo());
        statement.setObject(5, row.archiveDate());
        statement.setString(6, row.type());
        statement.setObject(7, row.pages());
        statement.setString(8, row.sjh());
        statement.setString(9, row.patientName());
        statement.setString(10, row.inpatientDepartment());
        statement.setString(11, row.patientId());
        statement.setObject(12, row.dischargeDate());
    }

    private int queryCount(String sql) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private DataExchangeImportResult result(
            MultipartFile file,
            String encoding,
            boolean dryRun,
            boolean canImport,
            int totalRows,
            int validRows,
            int insertedRows,
            int updatedRows,
            int duplicateRows,
            DataExchangeImportSupport.ErrorCollector errors
    ) {
        return new DataExchangeImportResult(
                DATASET,
                fileReader.safeFileName(file == null ? null : file.getOriginalFilename()),
                encoding,
                dryRun,
                canImport,
                totalRows,
                validRows,
                insertedRows,
                updatedRows,
                duplicateRows,
                errors.errorRowCount(),
                errors.truncated(),
                List.copyOf(errors.errors())
        );
    }

    private record ImportOutcome(int insertedRows, int updatedRows, int databaseDuplicateRows) {
    }

    private record StatisticsImportRow(
            int sourceRow,
            String bah,
            String cid,
            String openerNo,
            LocalDate archiveDate,
            String type,
            Integer pages,
            String sjh,
            String patientName,
            String inpatientDepartment,
            String patientId,
            LocalDate dischargeDate
    ) {
        String fingerprint() {
            return String.join("\u0001", Arrays.asList(
                    DataExchangeImportSupport.value(bah),
                    DataExchangeImportSupport.value(cid),
                    DataExchangeImportSupport.value(openerNo),
                    DataExchangeImportSupport.value(archiveDate),
                    DataExchangeImportSupport.value(type),
                    DataExchangeImportSupport.value(pages),
                    DataExchangeImportSupport.value(sjh),
                    DataExchangeImportSupport.value(patientName),
                    DataExchangeImportSupport.value(inpatientDepartment),
                    DataExchangeImportSupport.value(patientId),
                    DataExchangeImportSupport.value(dischargeDate)
            ));
        }
    }
}
