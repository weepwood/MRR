package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.service.importer.ArchiveImportClaimCheck;
import com.weepwood.imgapi.service.importer.DataExchangeImportSupport;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.cache.CacheManager;
import com.weepwood.imgapi.config.ScanQueryCacheInvalidation;
import org.springframework.stereotype.Service;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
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
        var report = new DataExchangeImportSupport.ImportReport(
                DATASET, fileReader.safeFileName(file == null ? null : file.getOriginalFilename()),
                parsed.encoding(), dryRun, errors);
        List<String> headers = DataExchangeImportSupport.validateHeaders(
                parsed.headers(),
                REQUIRED_HEADERS,
                IGNORED_HEADERS,
                "统计数据模板",
                errors
        );
        if (errors.hasErrors()) {
            return report.rejected(0, 0, 0);
        }

        LinkedHashMap<Registration, StatisticsImportRow> uniqueRows = new LinkedHashMap<>();
        Map<String, Registration> registrationsByShelf = new HashMap<>();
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
                    IGNORED_HEADERS
            );
            StatisticsImportRow row = normalizeRow(sourceRow.rowNumber(), values, errors);
            if (row == null) {
                continue;
            }

            Registration registration = row.registration();
            String shelf = registration.sjh();
            if (shelf != null) {
                Registration existing = registrationsByShelf.putIfAbsent(shelf, registration);
                if (existing != null && !existing.equals(registration)) {
                    errors.add(sourceRow.rowNumber(), "sjh", "同一上架号在文件中对应多组不同数据", shelf);
                    continue;
                }
            }
            if (uniqueRows.putIfAbsent(registration, row) != null) {
                fileDuplicateRows++;
            }
        }

        if (!errors.hasErrors()) {
            ArchiveImportClaimCheck.validate(uniqueRows.values().stream()
                    .map(r -> new ArchiveImportClaimCheck.Claim(r.sourceRow(), r.registration().bah(), r.registration().sjh())).toList(), errors);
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
        if (!dryRun && (outcome.changedRows() > 0 || outcome.insertedRows() > 0)) {
            ScanQueryCacheInvalidation.afterCommit(cacheManager);
        }
        return report.acceptedStatistics(totalRows, uniqueRows.size(), outcome.insertedRows(), outcome.matchedRows(),
                outcome.changedRows(), fileDuplicateRows + outcome.databaseDuplicateRows());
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
        return new StatisticsImportRow(rowNumber, new Registration(
                bah, cid, openerNo, archiveDate, type == null ? "未扫描" : type,
                pages, sjh, patientName, inpatientDepartment, patientId, dischargeDate));
    }

    // Only compare source calendar days. The legacy trigger has a narrower date grammar,
    // so passing it a reformatted unchanged value can write a previously empty master date.
    private static final String ARCHIVE_DAY = storedDay("t.date");
    private static final String DISCHARGE_DAY = storedDay("t.dischargedate");

    private static String storedDay(String column) {
        // Match parseCalendarDate's optional time and offset before removing the suffix.
        // Never cast a legacy timestamp or shift it through the server's time zone.
        String clock = "(?:[01]?[0-9]|2[0-3]):[0-5]?[0-9](?::[0-5]?[0-9](?:[.][0-9]{1,9})?)?";
        String offset = "(?:Z|[+-](?:(?:0[0-9]|1[0-7]):[0-5][0-9](?::[0-5][0-9])?|18:00(?::00)?))?";
        return """
                app.try_parse_date(replace(case when length(btrim(%1$s)) <= 10 then %1$s
                    else substring(btrim(%1$s) collate "C" from '^([0-9]{4}[-./][0-9]{1,2}[-./][0-9]{1,2})[T ]%2$s%3$s$')
                    end, '.', '-'))
                """.formatted(column, clock, offset);
    }

    // The legacy trigger republishes all non-null fields, even on a one-column edit.
    // Lock registrations before masters in stable order. Preview only writes the temp table.
    private int checkStatisticsProjection(boolean dryRun, DataExchangeImportSupport.ErrorCollector errors) {
        int flagged = jdbcTemplate.update("""
                with matched as materialized (
                    select s.source_row,
                           row(t.bah,t.cid,t.openerno,d.archived,coalesce(nullif(btrim(t.type),''),'未扫描'),
                               t.pages,t.patientname,t.inpatientdepartment,t.patientid,d.discharged)
                           is not distinct from
                           row(s.bah,s.cid,s.openerno,s.archive_date,s.archive_type,
                               s.pages,s.patientname,s.inpatientdepartment,s.patientid,s.dischargedate) as replay,
                           ((nullif(btrim(t.date), '') is not null and d.archived is null)
                            or (nullif(btrim(t.dischargedate), '') is not null and d.discharged is null)) as invalid_date
                    from pg_temp.mrr_statistics_import_stage s
                    join app.mr_statistics t on t.sjh=s.sjh
                    cross join lateral (select %s as archived, %s as discharged) d
                    %s
                )
                update pg_temp.mrr_statistics_import_stage s set unchanged=m.replay, invalid_date=m.invalid_date
                from matched m where (m.replay or m.invalid_date) and m.source_row=s.source_row
                """.formatted(ARCHIVE_DAY, DISCHARGE_DAY, dryRun ? "" : "order by t.id for update of t"));

        // 无法识别的旧日期既不是空白，也不能借一次普通更新直接覆盖。
        jdbcTemplate.query("""
                select source_row from pg_temp.mrr_statistics_import_stage
                where invalid_date order by source_row
                """, (org.springframework.jdbc.core.RowCallbackHandler) row ->
                errors.add(row.getInt(1), "date/dischargedate", "已有登记的归档或出院日期无法解析，请先核实原始登记", ""));
        if (errors.hasErrors()) return 0;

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
        // 异常日期已整批退回，剩下被标记的有号登记均为未变化行。
        return flagged;
    }

    private int markExistingAnchors() {
        // 无号记录已校验必须有病案号。先按原始编号等值连接，再逐字段判等。
        // try_parse_date 将异常和空白都转换成 NULL。任一匹配行有异常都要核对，不能据此新增或跳过。
        return jdbcTemplate.update("""
                with candidates as (
                    select s.source_row,
                           bool_or(bad.archived or bad.discharged) as invalid_date
                    from pg_temp.mrr_statistics_import_stage s
                    join app.mr_statistics t on t.bah = s.bah and t.sjh is null
                    cross join lateral (select %s as archived, %s as discharged) d
                    cross join lateral (
                        select d.archived is null and nullif(btrim(t.date), '') is not null as archived,
                               d.discharged is null and nullif(btrim(t.dischargedate), '') is not null as discharged
                    ) bad
                    where s.sjh is null
                      and t.cid is not distinct from s.cid
                      and t.openerno is not distinct from s.openerno
                      and (bad.archived or d.archived is not distinct from s.archive_date)
                      and coalesce(nullif(btrim(t.type), ''), '未扫描') = s.archive_type
                      and t.pages is not distinct from s.pages
                      and t.patientname is not distinct from s.patientname
                      and t.inpatientdepartment is not distinct from s.inpatientdepartment
                      and t.patientid is not distinct from s.patientid
                      and (bad.discharged or d.discharged is not distinct from s.dischargedate)
                    group by s.source_row
                )
                update pg_temp.mrr_statistics_import_stage s
                set existing_anchor=true, invalid_date=c.invalid_date
                from candidates c where c.source_row=s.source_row
                """.formatted(ARCHIVE_DAY, DISCHARGE_DAY));
    }

    private void checkPendingAnchors(DataExchangeImportSupport.ErrorCollector errors) {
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
    }

    private ImportOutcome stageAndImport(List<StatisticsImportRow> rows, boolean dryRun, DataExchangeImportSupport.ErrorCollector errors) {
        if (rows.isEmpty()) {
            return ImportOutcome.EMPTY;
        }

        jdbcTemplate.execute("drop table if exists pg_temp.mrr_statistics_import_stage");
        jdbcTemplate.execute("""
                create temporary table mrr_statistics_import_stage (
                    source_row integer not null,
                    existing_anchor boolean not null default false,
                    unchanged boolean not null default false,
                    invalid_date boolean not null default false,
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
                        values (?, app.normalize_medical_record_code(?), ?, ?, ?, ?, ?,
                                app.normalize_medical_record_code(?), ?, ?, ?, ?)
                        """,
                rows,
                JDBC_BATCH_SIZE,
                this::bindRow
        );

        // 仅暂存本连接的文件内容时无需排队。比对正式记录前仍按统计、主档的顺序取锁。
        jdbcTemplate.execute("select pg_advisory_xact_lock(hashtext('mrr.statistics.import'))");
        ArchiveImportClaimCheck.validateExisting(jdbcTemplate, ArchiveImportClaimCheck.Stage.STATISTICS, dryRun, errors);
        if (errors.hasErrors()) return ImportOutcome.EMPTY;
        int matchedRows = queryCount("""
                select count(*)
                from pg_temp.mrr_statistics_import_stage s
                where s.sjh is not null
                  and exists (
                      select 1 from mr_statistics t where t.sjh = s.sjh
                  )
                """);
        int databaseDuplicates = 0;
        if (rows.stream().anyMatch(row -> row.registration().sjh() == null)) {
            databaseDuplicates = markExistingAnchors();
            checkPendingAnchors(errors);
            if (errors.hasErrors()) return ImportOutcome.EMPTY;
        }
        int insertedRows = rows.size() - matchedRows - databaseDuplicates;

        if (!dryRun) {
            medicalAccess.requireCurrentWrite("record:edit");
        }
        int unchanged = checkStatisticsProjection(dryRun, errors);
        if (errors.hasErrors()) return ImportOutcome.EMPTY;

        int changedRows = matchedRows - unchanged;
        if (changedRows < 0 || insertedRows < 0) {
            throw new com.weepwood.imgapi.exception.BusinessException(409, "统计登记已变化，请重新校验");
        }
        if (!dryRun && (changedRows > 0 || insertedRows > 0)) {
            int changed = jdbcTemplate.update("""
                    update mr_statistics t
                    set bah = s.bah,
                        cid = s.cid,
                        openerno = s.openerno,
                        date = case when %s is not distinct from s.archive_date then t.date
                                    else to_char(s.archive_date, 'YYYY-MM-DD') end,
                        type = s.archive_type,
                        pages = s.pages,
                        patientname = s.patientname,
                        inpatientdepartment = s.inpatientdepartment,
                        patientid = s.patientid,
                        dischargedate = case when %s is not distinct from s.dischargedate then t.dischargedate
                                             else to_char(s.dischargedate, 'YYYY-MM-DD') end
                    from pg_temp.mrr_statistics_import_stage s
                    where s.sjh is not null and not s.unchanged
                      and t.sjh = s.sjh
                      and t.bah is not distinct from s.bah
                      and (t.archive_id is null or exists (
                          select 1 from app.mr_archive a where a.id=t.archive_id
                            and a.sjh=s.sjh and a.bah is not distinct from s.bah
                      ))
                    """.formatted(ARCHIVE_DAY, DISCHARGE_DAY));
            ArchiveImportClaimCheck.requireExpectedWrites(changedRows, changed);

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

        return new ImportOutcome(insertedRows, matchedRows, changedRows, databaseDuplicates);
    }

    private void bindRow(PreparedStatement statement, StatisticsImportRow row) throws SQLException {
        statement.setInt(1, row.sourceRow());
        Registration data = row.registration();
        statement.setString(2, data.bah());
        statement.setString(3, data.cid());
        statement.setString(4, data.openerNo());
        statement.setObject(5, data.archiveDate());
        statement.setString(6, data.type());
        statement.setObject(7, data.pages());
        statement.setString(8, data.sjh());
        statement.setString(9, data.patientName());
        statement.setString(10, data.inpatientDepartment());
        statement.setString(11, data.patientId());
        statement.setObject(12, data.dischargeDate());
    }

    private int queryCount(String sql) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private record ImportOutcome(int insertedRows, int matchedRows, int changedRows, int databaseDuplicateRows) {
        private static final ImportOutcome EMPTY = new ImportOutcome(0, 0, 0, 0);
    }

    private record StatisticsImportRow(int sourceRow, Registration registration) {}

    // 以字段值去重，保留首行行号。文本中出现分隔字符也不会混淆字段边界。
    private record Registration(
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
    }
}
