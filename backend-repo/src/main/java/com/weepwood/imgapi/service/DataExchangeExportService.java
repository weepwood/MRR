package com.weepwood.imgapi.service;

import com.weepwood.imgapi.service.importer.DataExchangeImportSupport;
import com.weepwood.imgapi.utils.ArchiveBoxStatus;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.Writer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import static com.weepwood.imgapi.utils.SearchPattern.containsPattern;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DataExchangeExportService {

    private static final int EXPORT_LIMIT = 100_000;

    private final JdbcTemplate jdbcTemplate;

    public DataExchangeExportService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void exportPatients(String keyword, Writer writer) throws IOException {
        exportPatients(keyword, null, writer, ignored -> {});
    }

    public void exportPatients(String keyword, Long afterId, Writer writer, Consumer<Volume> metadata) throws IOException {
        StringBuilder sql = new StringBuilder("""
                select id, bah, name, idcard, ruyuan, admissiontime, department, bingqu, chuangwei, sjh
                from mr_patient
                where 1 = 1
                """);
        List<Object> arguments = new ArrayList<>();
        String normalizedKeyword = trimToNull(keyword);
        if (normalizedKeyword != null) {
            sql.append("""
                     and (
                         bah ilike ?
                         or name ilike ?
                         or idcard ilike ?
                         or department ilike ?
                         or bingqu ilike ?
                         or chuangwei ilike ?
                     )
                    """);
            String pattern = containsPattern(normalizedKeyword);
            for (int index = 0; index < 6; index++) {
                arguments.add(pattern);
            }
        }
        streamVolume(sql, arguments, afterId, writer, metadata, List.of(
                "bah", "name", "idcard", "ruyuan", "admissiontime", "department", "bingqu", "chuangwei", "sjh"
        ), resultSet -> Arrays.asList(
                resultSet.getString("bah"),
                resultSet.getString("name"),
                resultSet.getString("idcard"),
                resultSet.getString("ruyuan"),
                resultSet.getString("admissiontime"),
                resultSet.getString("department"),
                resultSet.getString("bingqu"),
                resultSet.getString("chuangwei"),
                resultSet.getString("sjh")
        ));
    }

    public void exportStatistics(
            String keyword,
            String bah,
            String sjh,
            String type,
            String startDate,
            String endDate,
            Writer writer
    ) throws IOException {
        exportStatistics(keyword, bah, sjh, type, startDate, endDate, null, writer, ignored -> {});
    }

    public void exportStatistics(
            String keyword,
            String bah,
            String sjh,
            String type,
            String startDate,
            String endDate,
            Long afterId, Writer writer, Consumer<Volume> metadata
    ) throws IOException {
        StringBuilder sql = new StringBuilder("""
                select id, bah, cid, openerno, date, type, pages, sjh,
                       patientname, inpatientdepartment, patientid, dischargedate
                from mr_statistics
                where 1 = 1
                """);
        List<Object> arguments = new ArrayList<>();
        appendStatisticsFilters(sql, arguments, keyword, bah, sjh, type, startDate, endDate);
        streamVolume(sql, arguments, afterId, writer, metadata, StatisticsDataExchangeService.TEMPLATE_HEADERS, resultSet -> Arrays.asList(
                resultSet.getString("bah"),
                resultSet.getString("cid"),
                resultSet.getString("openerno"),
                resultSet.getString("date"),
                resultSet.getString("type"),
                nullableNumber(resultSet, "pages"),
                resultSet.getString("sjh"),
                resultSet.getString("patientname"),
                resultSet.getString("inpatientdepartment"),
                resultSet.getString("patientid"),
                resultSet.getString("dischargedate")
        ));
    }

    /**
     * Legacy physical master export. Preserve column names, filters and values;
     * nine copied registration attributes are not a confirmed source snapshot.
     */
    public void exportArchives(
            String keyword,
            String bah,
            String sjh,
            String patientId,
            String type,
            String startDate,
            String endDate,
            List<String> headers,
            Writer writer
    ) throws IOException {
        exportArchives(keyword, bah, sjh, patientId, type, startDate, endDate, headers, null, writer, ignored -> {});
    }

    public void exportArchives(
            String keyword,
            String bah,
            String sjh,
            String patientId,
            String type,
            String startDate,
            String endDate,
            List<String> headers,
            Long afterId, Writer writer, Consumer<Volume> metadata
    ) throws IOException {
        StringBuilder sql = new StringBuilder("""
                select id, sjh, bah, patient_id, patient_name, inpatient_department,
                       device_id, operator_no, archive_date, discharge_date, archive_type,
                       page_count, source_statistics_id
                from mr_archive
                where 1 = 1
                """);
        List<Object> arguments = new ArrayList<>();
        appendContains(sql, arguments, "bah", bah);
        appendContains(sql, arguments, "sjh", sjh);
        appendContains(sql, arguments, "patient_id", patientId);
        appendContains(sql, arguments, "archive_type", type);
        appendDateRange(sql, arguments, "archive_date", startDate, endDate);

        String normalizedKeyword = trimToNull(keyword);
        if (normalizedKeyword != null) {
            sql.append("""
                     and (
                         coalesce(patient_name, '') ilike ? escape '\\'
                         or coalesce(inpatient_department, '') ilike ? escape '\\'
                         or coalesce(device_id, '') ilike ? escape '\\'
                         or coalesce(operator_no, '') ilike ? escape '\\'
                     )
                    """);
            String pattern = containsPattern(normalizedKeyword);
            for (int index = 0; index < 4; index++) {
                arguments.add(pattern);
            }
        }
        streamVolume(sql, arguments, afterId, writer, metadata, headers, resultSet -> Arrays.asList(
                nullableNumber(resultSet, "id"),
                resultSet.getString("sjh"),
                resultSet.getString("bah"),
                resultSet.getString("patient_id"),
                resultSet.getString("patient_name"),
                resultSet.getString("inpatient_department"),
                resultSet.getString("device_id"),
                resultSet.getString("operator_no"),
                resultSet.getString("archive_date"),
                resultSet.getString("discharge_date"),
                resultSet.getString("archive_type"),
                nullableNumber(resultSet, "page_count"),
                nullableNumber(resultSet, "source_statistics_id")
        ));
    }

    public void exportArchiveBoxes(
            String keyword,
            String bah,
            String sjh,
            String boxNo,
            String status,
            Writer writer
    ) throws IOException {
        exportArchiveBoxes(keyword, bah, sjh, boxNo, status, null, writer, ignored -> {});
    }

    public void exportArchiveBoxes(
            String keyword,
            String bah,
            String sjh,
            String boxNo,
            String status,
            Long afterId, Writer writer, Consumer<Volume> metadata
    ) throws IOException {
        StringBuilder sql = new StringBuilder("""
                select id, bah, sjh, box_no, expected_box_no, status, remark
                from mr_archive_box_record abr
                where 1 = 1
                """);
        List<Object> arguments = new ArrayList<>();
        // 与 RecordFilters 一致。反查仅决定入选资格，不能把候选病案号写入导出列。
        if (trimToNull(bah) != null) {
            String raw = bah.trim();
            String key = MedicalRecordCodeUtils.toSearchTerm(raw);
            if (key.matches("[1-9][0-9]{4,}")) {
                // Same two indexed sources as the list. Only emit values from the stored box row.
                sql.append(" and abr.id in (select direct.id from mr_archive_box_record direct where ");
                appendLongBah(sql, arguments, "direct.bah", raw, key);
                sql.append(" union select linked.id from mr_statistics s join mr_archive_box_record linked on linked.sjh = s.sjh where ");
                appendLongBah(sql, arguments, "s.bah", raw, key);
                sql.append(")");
            } else {
                sql.append(" and (");
                appendBoxCode(sql, arguments, "abr.bah", raw);
                sql.append(" or exists (select 1 from mr_statistics s where s.sjh = abr.sjh and ");
                appendBoxCode(sql, arguments, "s.bah", raw);
                sql.append("))");
            }
        }
        if (trimToNull(sjh) != null) {
            sql.append(" and ");
            appendBoxCode(sql, arguments, "abr.sjh", sjh.trim());
        }
        appendContains(sql, arguments, "box_no", boxNo);
        String normalizedStatus = ArchiveBoxStatus.filter(status);
        if (normalizedStatus != null) {
            sql.append(" and status = ?");
            arguments.add(normalizedStatus);
        }
        String normalizedKeyword = trimToNull(keyword);
        if (normalizedKeyword != null) {
            sql.append("""
                     and (
                         coalesce(bah, '') ilike ?
                         or coalesce(sjh, '') ilike ?
                         or coalesce(box_no, '') ilike ?
                         or coalesce(expected_box_no, '') ilike ?
                         or coalesce(status, '') ilike ?
                         or coalesce(remark, '') ilike ?
                         or exists (select 1 from mr_statistics s where s.sjh = abr.sjh and s.bah ilike ?)
                     )
                    """);
            String pattern = containsPattern(normalizedKeyword);
            for (int index = 0; index < 7; index++) {
                arguments.add(pattern);
            }
        }
        streamVolume(sql, arguments, afterId, writer, metadata, ArchiveBoxDataExchangeService.TEMPLATE_HEADERS, resultSet -> Arrays.asList(
                resultSet.getString("bah"),
                resultSet.getString("sjh"),
                resultSet.getString("box_no"),
                resultSet.getString("expected_box_no"),
                resultSet.getString("status"),
                resultSet.getString("remark")
        ));
    }

    public record ScanVolume(int rows, Integer nextAfterId) {}

    public void exportScan(
            String bah,
            String sjh,
            String brxh,
            String folder,
            String filename,
            Integer btype,
            Long afterId,
            Writer writer
    ) throws IOException {
        exportScan(bah, sjh, brxh, folder, filename, btype, afterId, writer, ignored -> {});
    }

    public void exportScan(
            String bah,
            String sjh,
            String brxh,
            String folder,
            String filename,
            Integer btype,
            Long afterId,
            Writer writer,
            Consumer<ScanVolume> metadata
    ) throws IOException {
        StringBuilder sql = new StringBuilder("""
                select id, sjh, bah, brxh, folder, filename, btype, file_size
                from mr_scan
                where uploadflag <> 0
                """);
        List<Object> arguments = new ArrayList<>();
        appendContains(sql, arguments, "bah", bah);
        appendContains(sql, arguments, "sjh", sjh);
        appendContains(sql, arguments, "brxh", brxh);
        appendContains(sql, arguments, "folder", folder);
        appendContains(sql, arguments, "filename", filename);
        if (btype != null) {
            if (btype < 0 || btype > 15) {
                throw new IllegalArgumentException("图片类型必须位于 0 到 15");
            }
            sql.append(" and btype = ?");
            arguments.add(btype);
        }
        streamVolume(sql, arguments, afterId, writer,
                volume -> metadata.accept(new ScanVolume(volume.rows(), volume.nextAfterId() == null
                        ? null : Math.toIntExact(volume.nextAfterId()))),
                ScanDataExchangeService.TEMPLATE_HEADERS, rows -> Arrays.asList(
                        rows.getString("sjh"), rows.getString("bah"), rows.getString("brxh"),
                        rows.getString("folder"), rows.getString("filename"),
                        nullableNumber(rows, "btype"), nullableNumber(rows, "file_size")));
    }

    public record Volume(int rows, Long nextAfterId) {}

    private void streamVolume(StringBuilder sql, List<Object> arguments, Long afterId, Writer writer,
                              Consumer<Volume> metadata, List<String> headers, RowValuesExtractor extractor)
            throws IOException {
        if (afterId != null) {
            if (afterId < 0) {
                throw new IllegalArgumentException("起始 ID 不能小于 0");
            }
            sql.append(" and id > ?");
            arguments.add(afterId);
        }
        // Compute the page boundary before the first byte, not after the servlet has
        // committed. The window sees only the bounded N + 1 candidates, not the table.
        sql.append(" order by id limit ").append(EXPORT_LIMIT + 1);
        // Repeated nth_value probes into a spilled window are expensive. IDs are unique and
        // ascending, so the largest ID among the first N rows is exactly the resume cursor.
        // The N+1 probe contributes to volume_rows only, even when IDs contain gaps.
        String page = """
                select numbered.*, count(*) over () as volume_rows,
                       max(id) filter (where export_row <= %d) over () as last_exported
                from (
                    select candidate.*, row_number() over (order by id) as export_row
                    from (%s) candidate
                ) numbered
                order by id limit %d
                """.formatted(EXPORT_LIMIT, sql, EXPORT_LIMIT);
        try {
            jdbcTemplate.query(statementFor(page, arguments), (ResultSetExtractor<Void>) rows -> {
                try {
                    boolean present = rows.next();
                    int found = present ? rows.getInt("volume_rows") : 0;
                    Long next = found > EXPORT_LIMIT ? rows.getLong("last_exported") : null;
                    metadata.accept(new Volume(Math.min(found, EXPORT_LIMIT), next));
                    writeHeader(writer, headers);
                    while (present) {
                        writeCsvRow(writer, extractor.extract(rows));
                        present = rows.next();
                    }
                    writer.flush();
                    return null;
                } catch (IOException exception) {
                    throw new CsvWriteRuntimeException(exception);
                }
            });
        } catch (CsvWriteRuntimeException exception) {
            throw exception.getCause();
        }
    }

    private PreparedStatementCreator statementFor(String sql, List<Object> arguments) {
        return connection -> {
            var statement = connection.prepareStatement(sql);
            statement.setFetchSize(1_000);
            for (int index = 0; index < arguments.size(); index++) {
                statement.setObject(index + 1, arguments.get(index));
            }
            return statement;
        };
    }

    private void appendLongBah(StringBuilder sql, List<Object> arguments, String column, String raw, String key) {
        sql.append(column).append(" ilike ?");
        arguments.add(containsPattern(key));
        if (!raw.equals(key)) {
            sql.append(" and (").append(column).append(" ~ '^[0-9]+$' or ").append(column).append(" ilike ?)");
            arguments.add(containsPattern(raw));
        }
    }

    private void appendBoxCode(StringBuilder sql, List<Object> arguments, String column, String code) {
        sql.append("(").append(column).append(" ilike ?");
        arguments.add(containsPattern(code));
        String key = MedicalRecordCodeUtils.toSearchTerm(code);
        if (!key.equals(code)) {
            sql.append(" or (").append(column).append(" ~ '^[0-9]+$' and ");
            if ("0".equals(key)) {
                sql.append("coalesce(nullif(ltrim(").append(column).append(", '0'), ''), '0')");
            } else {
                sql.append(column);
            }
            sql.append(" like ?)");
            arguments.add(containsPattern(key));
        }
        sql.append(")");
    }

    private void appendStatisticsFilters(
            StringBuilder sql,
            List<Object> arguments,
            String keyword,
            String bah,
            String sjh,
            String type,
            String startDate,
            String endDate
    ) {
        appendContains(sql, arguments, "bah", MedicalRecordCodeUtils.toSearchTerm(bah));
        appendContains(sql, arguments, "sjh", MedicalRecordCodeUtils.toSearchTerm(sjh));
        String normalizedType = trimToNull(type);
        if (normalizedType != null) {
            sql.append(" and type = ?");
            arguments.add(normalizedType);
        }
        String normalizedStartDate = trimToNull(startDate);
        if (normalizedStartDate != null) {
            sql.append(" and app.try_parse_date(replace(date, '.', '-')) >= app.try_parse_date(replace(?, '.', '-'))");
            arguments.add(normalizedStartDate);
        }
        String normalizedEndDate = trimToNull(endDate);
        if (normalizedEndDate != null) {
            sql.append(" and app.try_parse_date(replace(date, '.', '-')) <= app.try_parse_date(replace(?, '.', '-'))");
            arguments.add(normalizedEndDate);
        }
        String normalizedKeyword = trimToNull(keyword);
        if (normalizedKeyword != null) {
            // Match the list's expression index. A literal cannot span the separator unless
            // the input contains that separator; preserve per-field matching in that case.
            if (normalizedKeyword.indexOf(1) < 0) {
                sql.append("""
                         and (bah ilike ? or sjh ilike ? or (
                             coalesce(cid, '') || chr(1) || coalesce(openerno, '')
                             || chr(1) || coalesce(date, '') || chr(1) || coalesce(type, '')
                             || chr(1) || coalesce(patientname, '') || chr(1) || coalesce(inpatientdepartment, '')
                             || chr(1) || coalesce(patientid, '') || chr(1) || coalesce(dischargedate, '')
                         ) ilike ?)
                        """);
                String pattern = containsPattern(normalizedKeyword);
                arguments.addAll(List.of(pattern, pattern, pattern));
                return;
            }
            sql.append("""
                     and (
                         bah ilike ?
                         or sjh ilike ?
                         or coalesce(cid, '') ilike ?
                         or coalesce(openerno, '') ilike ?
                         or coalesce(date, '') ilike ?
                         or coalesce(type, '') ilike ?
                         or coalesce(patientname, '') ilike ?
                         or coalesce(inpatientdepartment, '') ilike ?
                         or coalesce(patientid, '') ilike ?
                         or coalesce(dischargedate, '') ilike ?
                     )
                    """);
            String pattern = containsPattern(normalizedKeyword);
            for (int index = 0; index < 10; index++) {
                arguments.add(pattern);
            }
        }
    }

    private void appendDateRange(
            StringBuilder sql,
            List<Object> arguments,
            String column,
            String startDate,
            String endDate
    ) {
        String normalizedStartDate = trimToNull(startDate);
        if (normalizedStartDate != null) {
            sql.append(" and ").append(column).append(" >= app.try_parse_date(?)");
            arguments.add(normalizedStartDate);
        }
        String normalizedEndDate = trimToNull(endDate);
        if (normalizedEndDate != null) {
            sql.append(" and ").append(column).append(" <= app.try_parse_date(?)");
            arguments.add(normalizedEndDate);
        }
    }

    private void appendContains(
            StringBuilder sql,
            List<Object> arguments,
            String column,
            String value
    ) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            return;
        }
        // A nonempty literal pattern cannot match an empty string. Match the indexed columns directly.
        sql.append(" and ").append(column).append(" ilike ? escape '\\'");
        arguments.add(containsPattern(normalized));
    }

    private void writeHeader(Writer writer, List<String> headers) throws IOException {
        writer.write('\uFEFF');
        writer.write(String.join(",", headers));
        writer.write('\n');
    }

    private void writeCsvRow(Writer writer, List<String> values) throws IOException {
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                writer.write(',');
            }
            writer.write(escapeCsv(values.get(index)));
        }
        writer.write('\n');
    }

    private String escapeCsv(String value) {
        if (value == null) {
            return "";
        }
        String safeValue = DataExchangeImportSupport.protectSpreadsheetValue(value);
        boolean quoted = safeValue.indexOf(',') >= 0
                || safeValue.indexOf('"') >= 0
                || safeValue.indexOf('\r') >= 0
                || safeValue.indexOf('\n') >= 0;
        if (!quoted) {
            return safeValue;
        }
        return '"' + safeValue.replace("\"", "\"\"") + '"';
    }

    private String nullableNumber(ResultSet resultSet, String column) throws SQLException {
        Object value = resultSet.getObject(column);
        return value == null ? null : value.toString();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @FunctionalInterface
    private interface RowValuesExtractor {
        List<String> extract(ResultSet resultSet) throws SQLException;
    }

    private static final class CsvWriteRuntimeException extends RuntimeException {
        CsvWriteRuntimeException(IOException cause) {
            super(cause);
        }

        @Override
        public synchronized IOException getCause() {
            return (IOException) super.getCause();
        }
    }
}
