package com.weepwood.imgapi.unit.service.importer;

import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TabularImportFileReaderTest {
    private final TabularImportFileReader reader = new TabularImportFileReader();

    @ParameterizedTest
    @ValueSource(strings = {"1,2,private-extra", "\"1\"suffix,2", "1\"oops,2", "\"unclosed,2"})
    void rejectsMalformedCsvWithoutEchoingValues(String row) {
        assertThatThrownBy(() -> readCsv("a,b\n" + row, 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2")
                .hasMessageNotContaining("private-extra")
                .hasMessageNotContaining("suffix")
                .hasMessageNotContaining("oops")
                .hasMessageNotContaining("unclosed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void rejectsExcelDataOutsideHeaders(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("a");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("one");
            row.createCell(2).setCellValue("private-extra");
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("2")
                    .hasMessageNotContaining("private-extra");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void rejectsHiddenNumericDataOutsideHeaders(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("a");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("one");
            var hidden = row.createCell(1);
            hidden.setCellValue(123);
            var style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat("[>0]\"\";General"));
            hidden.setCellStyle(style);
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 2 行")
                    .hasMessageNotContaining("123");
        }
    }

    @Test
    void acceptsSparseExcelRowsAndFormattingOutsideHeaders() throws Exception {
        try (Workbook workbook = new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("a");
            header.createCell(1).setCellValue("b");
            sheet.createRow(1).createCell(0).setCellValue("one");
            sheet.getRow(1).createCell(5).setCellStyle(workbook.createCellStyle());
            var table = reader.read(excel(workbook, "xlsx"), 1_000_000, 10);
            assertThat(table.rows().getFirst().values()).containsExactly("one", "");
        }
    }

    @Test
    void stopsAtRowLimitBeforeParsingTheRestOfCsv() {
        assertThatThrownBy(() -> readCsv("a,b\n1,2\n3,4\n\"unclosed", 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("最多导入 1 行");
    }

    @Test
    void keepsCsvEscapesAndLogicalRowNumbersAcrossBlankAndMultilineRows() throws Exception {
        var table = readCsv("a,b\r\n\r\n\"one\r\ntwo\",\"say \"\"hi\"\"\"\r\n3\r\n", 2);
        assertThat(table.rows()).hasSize(2);
        assertThat(table.rows().getFirst().rowNumber()).isEqualTo(3);
        assertThat(table.rows().getFirst().values()).containsExactly("one\r\ntwo", "say \"hi\"");
        assertThat(table.rows().getLast().values()).containsExactly("3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTF-8", "UTF-16", "GB18030"})
    void preservesSupportedEncodings(String encoding) throws Exception {
        var file = new MockMultipartFile("file", "data.csv", "text/csv",
                "a,b\n中文,备注".getBytes(Charset.forName(encoding)));
        var table = reader.read(file, 1_000_000, 10);
        assertThat(table.rows().getFirst().values()).containsExactly("中文", "备注");
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void preservesExcelDatesIncludingMidnightAdmissionTime(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("ruyuan");
            header.createCell(1).setCellValue("admissiontime");
            var style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            var row = sheet.createRow(1);
            for (int column = 0; column < 2; column++) {
                var cell = row.createCell(column);
                cell.setCellValue(LocalDateTime.of(2024, 2, 29, 0, 0));
                cell.setCellStyle(style);
            }
            var table = reader.read(excel(workbook, extension), 1_000_000, 10);
            assertThat(table.rows().getFirst().values())
                    .containsExactly("2024-02-29", "2024-02-29 00:00:00");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void recalculatesDateFormulaBeforeNormalizingMidnight(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("admissiontime");
            header.createCell(1).setCellValue("ruyuan");
            header.createCell(2).setCellValue("name");
            var style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            var row = sheet.createRow(1);
            var admission = row.createCell(0);
            admission.setCellFormula("B2+1");
            admission.setCellStyle(style);
            var source = row.createCell(1);
            source.setCellValue(LocalDateTime.of(2024, 2, 27, 0, 0));
            source.setCellStyle(style);
            workbook.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(admission);
            source.setCellValue(LocalDateTime.of(2024, 2, 28, 0, 0));
            row.createCell(2).setCellValue("#REF!");

            var table = reader.read(excel(workbook, extension), 1_000_000, 10);
            assertThat(table.rows().getFirst().values())
                    .containsExactly("2024-02-29 00:00:00", "2024-02-28", "#REF!");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void rejectsRealErrorCellsInHeaders(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellErrorValue(FormulaError.REF.getCode());
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 1 行第 1 列").hasMessageNotContaining("#REF!");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void rejectsRecalculatedErrorsWithoutExposingCellContent(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("name");
            header.createCell(1).setCellValue("idcard");
            var row = sheet.createRow(2);
            var divisor = row.createCell(0);
            divisor.setCellValue(1);
            var formula = row.createCell(1);
            formula.setCellFormula("123456/A3");
            workbook.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(formula);
            divisor.setCellValue(0);

            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 3 行第 2 列")
                    .hasMessageNotContaining("123456").hasMessageNotContaining("#DIV/0!");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void requiresTextForLongNumericIdentifiersAndPreservesPaddedCodes(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("bah");
            header.createCell(1).setCellValue(" IDCard ");
            var row = sheet.createRow(1);
            var padded = workbook.createCellStyle();
            padded.setDataFormat(workbook.createDataFormat().getFormat("00000000"));
            row.createCell(0).setCellValue(123);
            row.getCell(0).setCellStyle(padded);
            var code = row.createCell(1);
            code.setCellValue("990000200001010001");
            assertThat(reader.read(excel(workbook, extension), 1_000_000, 10).rows().getFirst().values())
                    .containsExactly("00000123", "990000200001010001");

            var plain = workbook.createCellStyle();
            plain.setDataFormat(workbook.createDataFormat().getFormat("0"));
            code.setCellStyle(plain);
            code.setCellValue(990000200001010001d);
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 2 行第 2 列").hasMessageContaining("文本")
                    .hasMessageNotContaining("990000");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void unsupportedFormulaCannotReuseCachedDataOrEchoTheExpression(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("name");
            var cell = sheet.createRow(1).createCell(0);
            cell.setCellFormula("SYNTHETIC_MISSING(123456)");
            cell.setCellValue("synthetic-cache");
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 2 行第 1 列").hasMessageContaining("公式无法计算")
                    .hasMessageNotContaining("SYNTHETIC_MISSING").hasMessageNotContaining("123456")
                    .hasMessageNotContaining("synthetic-cache");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void rejectsLossyNumericCodeFormatsAndKeepsExactMasks(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue(" patientID ");
            var code = sheet.createRow(1).createCell(0);
            var style = workbook.createCellStyle();
            code.setCellStyle(style);
            code.setCellValue(123);
            style.setDataFormat(workbook.createDataFormat().getFormat("\"P-\"0000"));
            assertThat(reader.read(excel(workbook, extension), 1_000_000, 10).rows().getFirst().values())
                    .containsExactly("P-0123");
            style.setDataFormat(workbook.createDataFormat().getFormat("000-000"));
            assertThat(reader.read(excel(workbook, extension), 1_000_000, 10).rows().getFirst().values())
                    .containsExactly("000-123");
            code.setCellValue(123.125);
            style.setDataFormat(workbook.createDataFormat().getFormat("0.0000"));
            assertThat(reader.read(excel(workbook, extension), 1_000_000, 10).rows().getFirst().values())
                    .containsExactly("123.1250");

            code.setCellValue(12345.6);
            for (String format : new String[]{"00000000", "#,##0", "[>0]\"\";General", "yyyy-mm-dd",
                    "\"P-\"0000", "0%"}) {
                style.setDataFormat(workbook.createDataFormat().getFormat(format));
                assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                        .as("format %s", format)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("第 2 行第 1 列").hasMessageContaining("文本")
                        .hasMessageNotContaining("12345");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void generalFormatCannotCollapseTwoDistinctIdentifiers(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("cid");
            sheet.createRow(1).createCell(0).setCellValue(123_456_789_012_345d);
            sheet.createRow(2).createCell(0).setCellValue(123_456_789_012_346d);
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 2 行第 1 列").hasMessageContaining("文本")
                    .hasMessageNotContaining("123456").hasMessageNotContaining("1.23457");
            var style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat("0"));
            sheet.getRow(1).getCell(0).setCellStyle(style);
            sheet.getRow(2).getCell(0).setCellStyle(style);
            assertThat(reader.read(excel(workbook, extension), 1_000_000, 10).rows())
                    .extracting(row -> row.values().getFirst())
                    .containsExactly("123456789012345", "123456789012346");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void keepsRawValuesForIntegerChecksIncludingFormulaResults(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue(" PAGES ");
            header.createCell(1).setCellValue("filesize");
            header.createCell(2).setCellValue("btype");
            var row = sheet.createRow(1);
            var display = workbook.createCellStyle();
            display.setDataFormat(workbook.createDataFormat().getFormat("#,##0"));
            row.createCell(0).setCellFormula("1/4");
            row.createCell(1).setCellValue(12345);
            row.createCell(2).setCellValue(-0.1);
            row.forEach(cell -> cell.setCellStyle(display));
            var table = reader.read(excel(workbook, extension), 1_000_000, 10);
            assertThat(table.rows().getFirst().values()).containsExactly("0.25", "12345", "-0.1");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void acceptsFifteenDigitsButRequiresTextAtSixteenEvenForNumericFormulas(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("filesize");
            header.createCell(1).setCellValue("sjh");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue(999_999_999_999_999d);
            row.createCell(1).setCellValue("1000000000000000");
            assertThat(reader.read(excel(workbook, extension), 1_000_000, 10).rows().getFirst().values())
                    .containsExactly("999999999999999", "1000000000000000");
            row.getCell(1).setCellFormula("A2+1");
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 2 行第 2 列").hasMessageContaining("文本");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void enforcesExcelRowLimitIgnoringBlankRows(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("a");
            sheet.createRow(2).createCell(0).setCellValue("one");
            sheet.createRow(3).createCell(0).setCellValue("two");
            assertThatThrownBy(() -> reader.read(excel(workbook, extension), 1_000_000, 1))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("最多导入 1 行");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"UTF-8", "UTF-16LE", "UTF-16BE", "GB18030"})
    void rejectsTruncatedTextInsteadOfSilentlyReplacingData(String encoding) {
        String text = (encoding.equals("GB18030") ? "" : "\uFEFF") + "a,b\n1,private-中";
        byte[] bytes = text.getBytes(Charset.forName(encoding));
        var file = new MockMultipartFile("file", "test.csv", "text/csv",
                java.util.Arrays.copyOf(bytes, bytes.length - 1));
        assertThatThrownBy(() -> reader.read(file, 1_000_000, 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("编码").hasMessageNotContaining("private");
    }

    @Test
    void rejectsNulBeforeItIsTrimmedOrReachesPostgres() {
        assertThatThrownBy(() -> readCsv("a,b\n1,\"private\000value\"", 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("第 2 行").hasMessageNotContaining("private");
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    void rejectsExcelNulBeforeNormalization(String extension) throws Exception {
        try (Workbook workbook = extension.equals("xls") ? new HSSFWorkbook() : new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("a");
            // XSSF 写入原始 NUL 时会替换为问号，使用 OOXML 的转义表示生成真实输入。
            String nul = extension.equals("xls") ? "\000" : "_x0000_";
            sheet.createRow(2).createCell(0).setCellValue("private" + nul + "value");
            var file = excel(workbook, extension);
            assertThatThrownBy(() -> reader.read(file, 1_000_000, 10))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 3 行").hasMessageNotContaining("private");
        }
    }

    private TabularImportFileReader.ParsedTable readCsv(String text, int maxRows) throws Exception {
        return reader.read(new MockMultipartFile("file", "data.csv", "text/csv",
                text.getBytes(StandardCharsets.UTF_8)), 1_000_000, maxRows);
    }

    private MockMultipartFile excel(Workbook workbook, String extension) throws Exception {
        var output = new ByteArrayOutputStream();
        workbook.write(output);
        return new MockMultipartFile("file", "data." + extension, "application/octet-stream", output.toByteArray());
    }
}
