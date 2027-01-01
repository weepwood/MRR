package com.weepwood.imgapi.service.importer;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class TabularImportFileReader {

    private static final DateTimeFormatter NORMALIZED_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Pattern NON_DIGIT = Pattern.compile("[^0-9]");
    private static final Set<String> INTEGER_COLUMNS = Set.of("pages", "btype", "filesize");
    private static final Set<String> CODE_COLUMNS = Set.of(
            "bah", "sjh", "brxh", "idcard", "patientid", "cid", "openerno", "box_no", "expected_box_no");

    public ParsedTable read(MultipartFile file, long maxFileSize, int maxRows) throws IOException {
        validateFile(file, maxFileSize);
        String fileName = safeFileName(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        return fileName.endsWith(".csv") ? parseCsv(file.getBytes(), maxRows) : parseWorkbook(file, maxRows);
    }

    public String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "data";
        }
        String normalized = fileName.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    private void validateFile(MultipartFile file, long maxFileSize) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择需要导入的数据文件");
        }
        if (file.getSize() > maxFileSize) {
            throw new IllegalArgumentException("导入文件不能超过 " + (maxFileSize / 1024 / 1024) + " MB");
        }
        String fileName = safeFileName(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        if (!(fileName.endsWith(".csv") || fileName.endsWith(".xlsx") || fileName.endsWith(".xls"))) {
            throw new IllegalArgumentException("仅支持 CSV、XLSX 或 XLS 文件");
        }
    }

    private ParsedTable parseCsv(byte[] bytes, int maxRows) {
        DecodedText decoded = decodeCsv(bytes);
        List<SourceRow> records = parseCsvRecords(decoded.text(), maxRows);
        if (records.isEmpty()) {
            throw new IllegalArgumentException("CSV 文件没有表头");
        }
        for (SourceRow record : records) {
            for (int column = 0; column < record.values().size(); column++) {
                record.values().set(column,
                        DataExchangeImportSupport.restoreSpreadsheetProtectedValue(record.values().get(column)));
            }
        }
        return new ParsedTable(decoded.encoding(), records.getFirst().values(),
                records.subList(1, records.size()));
    }

    private ParsedTable parseWorkbook(MultipartFile file, int maxRows) throws IOException {
        try (var input = file.getInputStream(); Workbook workbook = WorkbookFactory.create(input)) {
            if (workbook.getNumberOfSheets() == 0) {
                throw new IllegalArgumentException("Excel 文件没有工作表");
            }
            Sheet sheet = workbook.getSheetAt(0);
            Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            if (headerRow == null) {
                throw new IllegalArgumentException("Excel 文件没有表头");
            }

            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            // 每个公式先显式重算，格式化时复用本次结果，避免再次求值。
            formatter.setUseCachedValuesForFormulaCells(true);
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            int columnCount = Math.max(0, headerRow.getLastCellNum());
            List<String> headers = new ArrayList<>(columnCount);
            for (int column = 0; column < columnCount; column++) {
                headers.add(checkText(formatExcelCell(headerRow.getCell(column), null, formatter, evaluator),
                        headerRow.getRowNum() + 1));
            }

            List<SourceRow> rows = new ArrayList<>();
            for (int rowIndex = headerRow.getRowNum() + 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
                Row row = sheet.getRow(rowIndex);
                if (row == null) {
                    continue;
                }
                for (int column = columnCount; column < row.getLastCellNum(); column++) {
                    Cell extra = row.getCell(column);
                    if (extra != null && extra.getCellType() != CellType.BLANK
                            && (extra.getCellType() != CellType.STRING || !extra.getStringCellValue().isBlank())) {
                        throw new IllegalArgumentException("第 " + (rowIndex + 1) + " 行存在表头以外的数据，请检查列数");
                    }
                }
                List<String> values = new ArrayList<>(columnCount);
                for (int column = 0; column < columnCount; column++) {
                    Cell cell = row.getCell(column);
                    values.add(checkText(formatExcelCell(cell, headers.get(column), formatter, evaluator), rowIndex + 1));
                }
                if (!DataExchangeImportSupport.isBlankRow(values)) {
                    checkRowLimit(rows.size(), maxRows);
                    rows.add(new SourceRow(rowIndex + 1, values));
                }
            }
            return new ParsedTable("Excel", headers, rows);
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("Excel 文件无法读取，请确认文件未损坏且格式正确", exception);
        }
    }

    private String formatExcelCell(Cell cell, String header, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            try {
                type = evaluator.evaluateFormulaCell(cell);
            } catch (RuntimeException unreadable) {
                throw cellError(cell, "公式无法计算，请核对后粘贴为值");
            }
        }
        if (type == CellType.ERROR) {
            throw cellError(cell, "包含 Excel 错误值，请检查单元格或公式");
        }
        if (type == CellType.NUMERIC && header != null) {
            String field = DataExchangeImportSupport.normalizeHeader(header);
            double value = cell.getNumericCellValue();
            // 与导出端 16 位起按文本保护的规则一致，显示格式无法恢复已丢失的精度。
            boolean identifier = CODE_COLUMNS.contains(field);
            if (Math.abs(value) >= 1e15 && (identifier || "filesize".equals(field))) {
                throw cellError(cell, "长数字可能已丢失精度，请核对原始资料并重新录为文本");
            }
            if (DateUtil.isCellDateFormatted(cell)) {
                if (identifier) {
                    throw cellError(cell, "编号被识别为日期，请核对原始资料并重新录为文本");
                }
                LocalDateTime dateTime = cell.getLocalDateTimeCellValue();
                if (!"admissiontime".equals(field) && LocalTime.MIDNIGHT.equals(dateTime.toLocalTime())) {
                    return dateTime.toLocalDate().toString();
                }
                return dateTime.format(NORMALIZED_DATE_TIME);
            }
            if (identifier) {
                return checkedIdentifier(cell, value, formatter.formatCellValue(cell));
            }
            if (INTEGER_COLUMNS.contains(field)) {
                // 按原值执行非负整数和范围校验，保留被显示格式舍去的小数。
                return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
            }
        }
        return formatter.formatCellValue(cell);
    }

    private String checkedIdentifier(Cell cell, double value, String display) {
        // 编号可保留补零、分组或文字前缀。数字显示若发生取整或缩写，不能据此关联病案。
        if (!display.isBlank()) {
            var original = BigDecimal.valueOf(value);
            try {
                var shown = new BigDecimal(display.strip().replace(",", ""));
                if (shown.compareTo(original) == 0) {
                    return display;
                }
            } catch (NumberFormatException customCode) {
                // 例如 P-0123 和 000-123，保留显示形式，仍须能从数字部分核对原值。
                String digits = NON_DIGIT.matcher(display).replaceAll("");
                if (!digits.isEmpty() && new BigDecimal(digits).compareTo(original) == 0) {
                    return display;
                }
            }
        }
        throw cellError(cell, "编号显示与原始数值不一致，请核对原始资料并重新录为文本");
    }

    private IllegalArgumentException cellError(Cell cell, String problem) {
        return new IllegalArgumentException("第 " + (cell.getRowIndex() + 1)
                + " 行第 " + (cell.getColumnIndex() + 1) + " 列" + problem);
    }

    private DecodedText decodeCsv(byte[] bytes) {
        if (startsWith(bytes, (byte) 0xEF, (byte) 0xBB, (byte) 0xBF)) {
            return new DecodedText(decodeStrict(bytes, 3, StandardCharsets.UTF_8), "UTF-8 (BOM)");
        }
        if (startsWith(bytes, (byte) 0xFF, (byte) 0xFE)) {
            return new DecodedText(decodeStrict(bytes, 2, StandardCharsets.UTF_16LE), "UTF-16LE");
        }
        if (startsWith(bytes, (byte) 0xFE, (byte) 0xFF)) {
            return new DecodedText(decodeStrict(bytes, 2, StandardCharsets.UTF_16BE), "UTF-16BE");
        }

        Charset utf16 = detectUtf16WithoutBom(bytes);
        if (utf16 != null) {
            return new DecodedText(decodeStrict(bytes, 0, utf16), utf16.displayName());
        }

        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
            return new DecodedText(text, "UTF-8");
        } catch (CharacterCodingException ignored) {
            Charset gb18030 = Charset.forName("GB18030");
            return new DecodedText(decodeStrict(bytes, 0, gb18030), "GB18030");
        }
    }

    // 已选定的编码不能以替换字符吞掉损坏的编号或文本。
    private String decodeStrict(byte[] bytes, int offset, Charset charset) {
        try {
            return charset.newDecoder().decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("CSV 编码错误或文件不完整，请检查后重新导入");
        }
    }

    private String checkText(String value, int rowNumber) {
        if (value.indexOf('\0') >= 0) {
            throw invalidNul(rowNumber);
        }
        return value;
    }

    private IllegalArgumentException invalidNul(int rowNumber) {
        return new IllegalArgumentException("第 " + rowNumber + " 行包含空字符（NUL），请检查原文件");
    }

    private Charset detectUtf16WithoutBom(byte[] bytes) {
        int sampleLength = Math.min(bytes.length, 512);
        if (sampleLength < 8) {
            return null;
        }
        int zeroEven = 0;
        int zeroOdd = 0;
        for (int index = 0; index < sampleLength; index++) {
            if (bytes[index] == 0) {
                if ((index & 1) == 0) {
                    zeroEven++;
                } else {
                    zeroOdd++;
                }
            }
        }
        int pairs = sampleLength / 2;
        if (zeroOdd > pairs / 3 && zeroEven < pairs / 10) {
            return StandardCharsets.UTF_16LE;
        }
        if (zeroEven > pairs / 3 && zeroOdd < pairs / 10) {
            return StandardCharsets.UTF_16BE;
        }
        return null;
    }

    private boolean startsWith(byte[] bytes, byte... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if (bytes[index] != prefix[index]) {
                return false;
            }
        }
        return true;
    }

    private List<SourceRow> parseCsvRecords(String text, int maxRows) {
        List<SourceRow> records = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean closedQuote = false;
        int rowNumber = 1;

        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (current == '\0') {
                throw invalidNul(rowNumber);
            }
            if (quoted) {
                if (current == '"') {
                    if (index + 1 < text.length() && text.charAt(index + 1) == '"') {
                        field.append('"');
                        index++;
                    } else {
                        quoted = false;
                        closedQuote = true;
                    }
                } else {
                    field.append(current);
                }
                continue;
            }

            if (current == '"' && field.isEmpty()) {
                if (closedQuote) {
                    throw invalidCsvQuote(rowNumber);
                }
                quoted = true;
            } else if (current == ',') {
                row.add(field.toString());
                field.setLength(0);
                closedQuote = false;
                if (!records.isEmpty() && row.size() >= records.getFirst().values().size()) {
                    throw new IllegalArgumentException("第 " + rowNumber + " 行存在表头以外的数据，请检查列数");
                }
            } else if (current == '\r' || current == '\n') {
                row.add(field.toString());
                field.setLength(0);
                addCsvRecord(records, row, rowNumber++, maxRows);
                row = new ArrayList<>();
                closedQuote = false;
                if (current == '\r' && index + 1 < text.length() && text.charAt(index + 1) == '\n') {
                    index++;
                }
            } else {
                if (closedQuote || current == '"') {
                    throw invalidCsvQuote(rowNumber);
                }
                field.append(current);
            }
        }

        if (quoted) {
            throw invalidCsvQuote(rowNumber);
        }
        if (!field.isEmpty() || !row.isEmpty() || closedQuote) {
            row.add(field.toString());
            addCsvRecord(records, row, rowNumber, maxRows);
        }
        return records;
    }

    private void addCsvRecord(List<SourceRow> records, List<String> values, int rowNumber, int maxRows) {
        if (!records.isEmpty()) {
            if (DataExchangeImportSupport.isBlankRow(values)) {
                return;
            }
            checkRowLimit(records.size() - 1, maxRows);
        }
        records.add(new SourceRow(rowNumber, values));
    }

    private void checkRowLimit(int currentRows, int maxRows) {
        if (currentRows >= maxRows) {
            throw new IllegalArgumentException("单次最多导入 " + maxRows + " 行数据，请拆分文件后重试");
        }
    }

    private IllegalArgumentException invalidCsvQuote(int rowNumber) {
        return new IllegalArgumentException("第 " + rowNumber + " 行 CSV 引号格式错误，请检查引号是否闭合或转义");
    }

    public record ParsedTable(String encoding, List<String> headers, List<SourceRow> rows) {
    }

    public record SourceRow(int rowNumber, List<String> values) {
        /** 空字段须显式保留分隔符。缺少分隔符时无法推断是行尾留空还是中间列错位。 */
        public String columnCountError(int expected) {
            if (values.size() == expected) {
                return null;
            }
            return "CSV 行与表头列数不一致，表头 " + expected + " 列，实际 " + values.size()
                    + " 列。空字段请保留分隔符";
        }
    }

    private record DecodedText(String text, String encoding) {
    }
}
