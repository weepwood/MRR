package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.resp.PatientImportError;
import com.weepwood.imgapi.dto.resp.PatientImportResult;
import com.weepwood.imgapi.dto.resp.PatientImportWarnings;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.importer.DataExchangeImportSupport;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class PatientImportService {

    private static final long MAX_FILE_SIZE = 20L * 1024L * 1024L;
    private static final int MAX_ROWS = 100_000;
    private static final int MAX_REPORTED_ERRORS = 200;
    private static final int MAX_CELL_LENGTH = 2_000;
    private static final int JDBC_BATCH_SIZE = 1_000;

    private static final List<String> REQUIRED_HEADERS = List.of(
            "bah", "name", "idcard", "ruyuan", "admissiontime", "department", "bingqu", "chuangwei"
    );
    private static final Set<String> ALLOWED_IGNORED_HEADERS = Set.of(
            "brxh", "id", "keshicode", "bingqucode"
    );
    private final JdbcTemplate jdbcTemplate;
    private final TabularImportFileReader fileReader;
    private final MedicalAccess medicalAccess;

    public PatientImportService(JdbcTemplate jdbcTemplate, TabularImportFileReader fileReader, MedicalAccess medicalAccess) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileReader = fileReader;
        this.medicalAccess = medicalAccess;
    }

    @Transactional(rollbackFor = Exception.class)
    public PatientImportResult importPatients(MultipartFile file, boolean dryRun) throws IOException {
        TabularImportFileReader.ParsedTable parsedFile = fileReader.read(file, MAX_FILE_SIZE, MAX_ROWS);
        ErrorCollector errors = new ErrorCollector();
        List<String> headers = validateAndNormalizeHeaders(parsedFile.headers(), errors);

        if (errors.hasErrors()) {
            return result(file, parsedFile.encoding(), dryRun, false, 0, 0, 0, 0, errors, null);
        }

        Map<Registration, PatientRow> uniqueRows = new LinkedHashMap<>();
        int totalRows = 0;
        int fileDuplicateRows = 0;
        int dateConflicts = 0;
        int sourceOnlyShelves = 0;

        for (TabularImportFileReader.SourceRow sourceRow : parsedFile.rows()) {
            if (isBlankRow(sourceRow.values())) {
                continue;
            }
            totalRows++;
            String columnError = sourceRow.columnCountError(headers.size());
            if (columnError != null) {
                errors.add(sourceRow.rowNumber(), "row", columnError, "");
                continue;
            }

            Map<String, String> values = toValueMap(headers, sourceRow.values());
            Registration registration = normalizeRow(sourceRow.rowNumber(), values, errors);
            if (registration == null) {
                continue;
            }

            if (PatientAdmissionTime.hasDateConflict(registration.ruyuan(), registration.admissionTime())) {
                dateConflicts++;
            }
            if (registration.sjh() != null && !MedicalRecordCodeUtils.isSupportedNumericCode(registration.sjh())) {
                sourceOnlyShelves++;
            }

            // 同次登记按规范化字段判重，保留首次出现的源行号。
            if (uniqueRows.putIfAbsent(registration, new PatientRow(sourceRow.rowNumber(), registration)) != null) {
                fileDuplicateRows++;
            }
        }

        var warnings = dateConflicts + sourceOnlyShelves == 0
                ? null : new PatientImportWarnings(dateConflicts, sourceOnlyShelves);
        if (errors.hasErrors()) {
            return result(
                    file,
                    parsedFile.encoding(),
                    dryRun,
                    false,
                    totalRows,
                    uniqueRows.size(),
                    0,
                    fileDuplicateRows,
                    errors, warnings
            );
        }

        List<PatientRow> rows = new ArrayList<>(uniqueRows.values());
        DatabaseImportOutcome databaseOutcome = stageAndImport(rows, dryRun, errors);
        return result(
                file,
                parsedFile.encoding(),
                dryRun,
                !errors.hasErrors(),
                totalRows,
                rows.size() - errors.errorRowCount(),
                databaseOutcome.insertedRows(),
                fileDuplicateRows + databaseOutcome.databaseDuplicateRows(),
                errors, warnings
        );
    }

    private List<String> validateAndNormalizeHeaders(List<String> rawHeaders, ErrorCollector errors) {
        List<String> headers = new ArrayList<>(rawHeaders.size());
        Set<String> seen = new LinkedHashSet<>();
        Set<String> allowed = new LinkedHashSet<>(REQUIRED_HEADERS);
        allowed.addAll(ALLOWED_IGNORED_HEADERS);
        allowed.add("sjh");

        for (String rawHeader : rawHeaders) {
            String header = normalizeHeader(rawHeader);
            headers.add(header);
            if (header.isEmpty()) {
                errors.add(1, "header", "表头中存在空字段名", "");
            } else if (!seen.add(header)) {
                errors.add(1, header, "字段名称重复", header);
            } else if (!allowed.contains(header)) {
                errors.add(1, header, "未知字段；请使用患者导入模板中的字段名称", header);
            }
        }

        for (String requiredHeader : REQUIRED_HEADERS) {
            if (!seen.contains(requiredHeader)) {
                errors.add(1, requiredHeader, "缺少必需字段", requiredHeader);
            }
        }
        return headers;
    }

    private Registration normalizeRow(int rowNumber, Map<String, String> values, ErrorCollector errors) {
        int before = errors.size();
        String bah = normalizeText(values.get("bah"));
        String sjh = null;
        try {
            sjh = MedicalRecordCodeUtils.normalizeSourceShelf(values.get("sjh"));
        } catch (IllegalArgumentException exception) {
            errors.add(rowNumber, "sjh", exception.getMessage(), "");
        }
        String name = normalizeText(values.get("name"));
        String idCard = normalizeText(values.get("idcard"));
        String department = normalizeText(values.get("department"));
        String bingqu = normalizeText(values.get("bingqu"));
        String chuangwei = normalizeText(values.get("chuangwei"));

        if (bah == null) {
            errors.add(rowNumber, "bah", "病案号不能为空", "");
        } else if (looksLikeScientificNotation(bah)) {
            errors.add(rowNumber, "bah", "病案号疑似被表格软件转换为科学计数法", bah);
        }
        if (idCard != null && looksLikeScientificNotation(idCard)) {
            errors.add(rowNumber, "idcard", "身份证号疑似被表格软件转换为科学计数法", idCard);
        }

        validateLength(rowNumber, "bah", bah, errors);
        validateLength(rowNumber, "name", name, errors);
        validateLength(rowNumber, "idcard", idCard, errors);
        validateLength(rowNumber, "department", department, errors);
        validateLength(rowNumber, "bingqu", bingqu, errors);
        validateLength(rowNumber, "chuangwei", chuangwei, errors);

        LocalDate ruyuan = parseDate(rowNumber, values.get("ruyuan"), errors);
        String admissionTime = parseDateTime(rowNumber, ruyuan, values.get("admissiontime"), errors);

        if (errors.size() > before) {
            return null;
        }
        return new Registration(bah, name, idCard, ruyuan, admissionTime, department, bingqu, chuangwei, sjh);
    }

    private LocalDate parseDate(int rowNumber, String rawValue, ErrorCollector errors) {
        String value = normalizeText(rawValue);
        if (value == null) {
            return null;
        }
        LocalDate date = DataExchangeImportSupport.parseCalendarDate(value);
        if (date == null) {
            errors.add(rowNumber, "ruyuan", "入院日期或附带时间无效，请核对后按 YYYY-MM-DD 填写", value);
        }
        return date;
    }

    private String parseDateTime(int rowNumber, LocalDate admissionDate, String rawValue, ErrorCollector errors) {
        String value = normalizeText(rawValue);
        if (value == null) {
            return null;
        }
        try {
            return PatientAdmissionTime.normalize(admissionDate, value);
        } catch (IllegalArgumentException invalid) {
            errors.add(rowNumber, "admissiontime", invalid.getMessage(), value);
        }
        return null;
    }

    private void validateLength(int rowNumber, String field, String value, ErrorCollector errors) {
        if (value != null && value.length() > MAX_CELL_LENGTH) {
            errors.add(rowNumber, field, "字段内容超过 " + MAX_CELL_LENGTH + " 个字符", value);
        }
    }

    private static final String EXACT_PATIENT = "SELECT 1 FROM mr_patient p WHERE "
            + SearchMapper.SAME_REGISTRATION + " AND " + SearchMapper.SAME_SHELF;

    private DatabaseImportOutcome stageAndImport(List<PatientRow> rows, boolean dryRun, ErrorCollector errors) {
        if (rows.isEmpty()) {
            return new DatabaseImportOutcome(0, 0);
        }

        jdbcTemplate.execute("drop table if exists pg_temp.mrr_patient_import_stage");
        jdbcTemplate.execute("""
                create temporary table mrr_patient_import_stage (
                    seq integer not null,
                    bah text,
                    name text,
                    idcard text,
                    ruyuan date,
                    admissiontime text,
                    department text,
                    bingqu text,
                    chuangwei text,
                    sjh text
                ) on commit drop
                """);

        jdbcTemplate.batchUpdate(
                """
                        insert into pg_temp.mrr_patient_import_stage
                        (seq, bah, name, idcard, ruyuan, admissiontime, department, bingqu, chuangwei, sjh)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                rows,
                JDBC_BATCH_SIZE,
                this::bindPatientRow
        );

        // 暂存表是会话私有的。只在比对正式数据前取锁，和编辑一致，先登记锁再复核写权限。
        if (!dryRun && !Boolean.FALSE.equals(
                jdbcTemplate.queryForObject(SearchMapper.PATIENT_INCOMPATIBLE_ISOLATION, Boolean.class))) {
            throw new BusinessException(409, "无法在当前事务中复核患者登记，请使用 READ COMMITTED 事务重新导入");
        }
        jdbcTemplate.execute(SearchMapper.PATIENT_WRITE_LOCK);
        // 同次登记缺失上架号时，不依据文件顺序决定跳过还是新增。
        jdbcTemplate.query("""
                WITH observed AS (
                    SELECT s.*, bool_or(sjh IS NULL) OVER encounter AS missing,
                           bool_or(sjh IS NOT NULL) OVER encounter AS supplied
                    FROM pg_temp.mrr_patient_import_stage s
                    WINDOW encounter AS (PARTITION BY bah, name, idcard, ruyuan, admissiontime,
                                                      department, bingqu, chuangwei)
                )
                SELECT seq FROM observed s
                WHERE (missing AND supplied) OR EXISTS (
                    SELECT 1 FROM mr_patient p
                    WHERE %s AND %s
                )
                ORDER BY seq
                """.formatted(SearchMapper.SAME_REGISTRATION, SearchMapper.MISSING_ONE_SHELF),
                (org.springframework.jdbc.core.RowCallbackHandler) row ->
                errors.add(row.getInt(1), "sjh", "相同登记信息一方缺少上架号，可能重复，请核实来源", ""));
        if (errors.hasErrors()) return new DatabaseImportOutcome(0, 0);

        Integer databaseDuplicates = jdbcTemplate.queryForObject("""
                select count(*) from pg_temp.mrr_patient_import_stage s
                where exists (
                """ + EXACT_PATIENT + ")", Integer.class);

        if (databaseDuplicates == null || databaseDuplicates < 0 || databaseDuplicates > rows.size()) {
            throw new IllegalStateException("患者导入重复行统计异常");
        }
        int insertedRows = 0;
        if (!dryRun) {
            // Parsing and temporary staging stay outside the authorization fence.
            medicalAccess.requireCurrentWrite("record:edit");
            insertedRows = jdbcTemplate.update("""
                    insert into mr_patient
                    (bah, name, idcard, ruyuan, admissiontime, department, bingqu, chuangwei, sjh)
                    select s.bah, s.name, s.idcard, s.ruyuan, s.admissiontime,
                           s.department, s.bingqu, s.chuangwei, s.sjh
                    from pg_temp.mrr_patient_import_stage s
                    where not exists (
                    """ + EXACT_PATIENT + ") order by s.seq");
            if (insertedRows != rows.size() - databaseDuplicates) {
                throw new IllegalStateException("患者导入写入行数与预期不符");
            }
        }
        return new DatabaseImportOutcome(databaseDuplicates, insertedRows);
    }

    private void bindPatientRow(PreparedStatement statement, PatientRow row) throws SQLException {
        statement.setInt(1, row.sourceRow());
        Registration data = row.registration();
        statement.setString(2, data.bah());
        statement.setString(3, data.name());
        statement.setString(4, data.idCard());
        statement.setObject(5, data.ruyuan());
        statement.setString(6, data.admissionTime());
        statement.setString(7, data.department());
        statement.setString(8, data.bingqu());
        statement.setString(9, data.chuangwei());
        statement.setString(10, data.sjh());
    }

    private PatientImportResult result(
            MultipartFile file,
            String encoding,
            boolean dryRun,
            boolean canImport,
            int totalRows,
            int validRows,
            int insertedRows,
            int duplicateRows,
            ErrorCollector errors,
            PatientImportWarnings warnings
    ) {
        return new PatientImportResult(
                safeFileName(file.getOriginalFilename()),
                encoding,
                dryRun,
                canImport,
                totalRows,
                validRows,
                insertedRows,
                duplicateRows,
                errors.errorRowCount(),
                errors.truncated(),
                List.copyOf(errors.errors()),
                warnings
        );
    }

    private Map<String, String> toValueMap(List<String> headers, List<String> row) {
        Map<String, String> values = new LinkedHashMap<>();
        for (int column = 0; column < headers.size(); column++) {
            String header = headers.get(column);
            if (!header.isEmpty() && !ALLOWED_IGNORED_HEADERS.contains(header)) {
                values.put(header, column < row.size() ? row.get(column) : "");
            }
        }
        return values;
    }

    private boolean isBlankRow(List<String> values) {
        return values.stream().allMatch(value -> value == null || value.trim().isEmpty());
    }

    private String normalizeHeader(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeText(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private boolean looksLikeScientificNotation(String value) {
        return value.matches("[+-]?\\d+(?:\\.\\d+)?[eE][+-]?\\d+");
    }

    private String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "patients";
        }
        return fileName.replace('\\', '/').substring(fileName.replace('\\', '/').lastIndexOf('/') + 1);
    }

    private static final class ErrorCollector {
        private final List<PatientImportError> errors = new ArrayList<>();
        private final Set<Integer> errorRows = new LinkedHashSet<>();
        private int errorCount;
        private boolean truncated;

        void add(int rowNumber, String field, String message, String rawValue) {
            errorCount++;
            errorRows.add(rowNumber);
            if (errors.size() >= MAX_REPORTED_ERRORS) {
                truncated = true;
                return;
            }
            errors.add(new PatientImportError(rowNumber, field, message, maskValue(field, rawValue)));
        }

        int size() {
            return errorCount;
        }

        boolean hasErrors() {
            return !errorRows.isEmpty();
        }

        int errorRowCount() {
            return errorRows.size();
        }

        boolean truncated() {
            return truncated;
        }

        List<PatientImportError> errors() {
            return errors;
        }

        private static String maskValue(String field, String rawValue) {
            if (rawValue == null) {
                return "";
            }
            String value = rawValue.strip();
            if ("idcard".equals(field) && value.length() > 7) {
                value = value.substring(0, 3) + "*".repeat(value.length() - 7) + value.substring(value.length() - 4);
            }
            return value.length() <= 80 ? value : value.substring(0, 80) + "…";
        }
    }

    private record DatabaseImportOutcome(int databaseDuplicateRows, int insertedRows) {
    }

    private record PatientRow(int sourceRow, Registration registration) {}

    private record Registration(
            String bah,
            String name,
            String idCard,
            LocalDate ruyuan,
            String admissionTime,
            String department,
            String bingqu,
            String chuangwei,
            String sjh
    ) {}
}
