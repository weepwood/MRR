package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.controller.DataExchangeController;
import com.weepwood.imgapi.dto.req.PatientUpdateRequest;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.ArchiveBoxDataExchangeService;
import com.weepwood.imgapi.service.DataExchangeExportService;
import com.weepwood.imgapi.service.PatientImportService;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.StatisticsDataExchangeService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@MybatisTest
@Import({TabularImportFileReader.class, PatientImportService.class, com.weepwood.imgapi.service.PatientService.class, StatisticsDataExchangeService.class,
        ArchiveBoxDataExchangeService.class, ScanDataExchangeService.class, DataExchangeExportService.class})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DataExchangeValidationPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.weepwood.imgapi.security.MedicalAccess importAccess;

    private static final String PATIENT_HEADERS = "bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei\n";
    private static final String STATISTICS_HEADERS =
            "bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate\n";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PatientImportService patients;

    /**
     * 这些用例只验证导入校验与回滚，不关心查询缓存；用 mock 代替真实 CacheManager，
     * 避免在导入流程中启用缓存切面。
     */
    @MockitoBean private org.springframework.cache.CacheManager cacheManager;
    @Autowired private StatisticsDataExchangeService statistics;
    @Autowired private ArchiveBoxDataExchangeService boxes;
    @Autowired private ScanDataExchangeService scans;
    @Autowired private DataExchangeExportService exports;

    @BeforeEach
    void clearData() {
        jdbc.execute("truncate app.mr_patient, app.mr_scan, app.mr_archive_box_record, "
                + "app.mr_statistics, app.mr_archive restart identity cascade");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void patientPanelCanDistinguishFileRejectionFromRowErrors(boolean dryRun) throws Exception {
        var controller = new DataExchangeController(patients, statistics, boxes, scans, exports);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        String url = "/api/v1/data-exchange/patients/import";
        try (var workbook = new XSSFWorkbook()) {
            var row = sheetWithHeaders(workbook, PATIENT_HEADERS).createRow(1);
            row.createCell(0).setCellValue(1_000_000_000_000_001d);
            mvc.perform(multipart(url).file(xlsx(workbook)).param("dryRun", Boolean.toString(dryRun)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(400))
                    .andExpect(jsonPath("$.message").value("第 2 行第 1 列长数字可能已丢失精度，请核对原始资料并重新录为文本"))
                    .andExpect(jsonPath("$.data").doesNotExist());
            assertThat(count("mr_patient")).isZero();

            row.getCell(0).setCellValue("00000123");
            row.createCell(3).setCellValue("2024-02-30");
            mvc.perform(multipart(url).file(xlsx(workbook)).param("dryRun", Boolean.toString(dryRun)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.canImport").value(false))
                    .andExpect(jsonPath("$.data.dryRun").value(dryRun))
                    .andExpect(jsonPath("$.data.errors[0].rowNumber").value(2))
                    .andExpect(jsonPath("$.data.errors[0].field").value("ruyuan"));
            assertThat(count("mr_patient")).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void excelErrorInLastPatientStopsTheEntireImport(boolean dryRun) throws Exception {
        try (var workbook = new XSSFWorkbook()) {
            var sheet = sheetWithHeaders(workbook, PATIENT_HEADERS);
            sheet.createRow(1).createCell(0).setCellValue("00000123");
            var invalid = sheet.createRow(2);
            invalid.createCell(0).setCellValue("00000124");
            invalid.createCell(1).setCellFormula("123456/0");
            var file = xlsx(workbook);

            assertThatThrownBy(() -> patients.importPatients(file, dryRun))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 3 行第 2 列").hasMessageNotContaining("123456");
            assertThat(count("mr_patient")).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void roundedFormulaCannotCreateADifferentPatientCode(boolean dryRun) throws Exception {
        try (var workbook = new XSSFWorkbook()) {
            var sheet = sheetWithHeaders(workbook, PATIENT_HEADERS);
            sheet.createRow(1).createCell(0).setCellValue("00000123");
            var code = sheet.createRow(2).createCell(0);
            code.setCellFormula("1236/10");
            var style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat("00000000"));
            code.setCellStyle(style);
            var file = xlsx(workbook);

            assertThatThrownBy(() -> patients.importPatients(file, dryRun))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("第 3 行第 1 列").hasMessageContaining("文本")
                    .hasMessageNotContaining("1236").hasMessageNotContaining("00000124");
            assertThat(count("mr_patient")).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void patientFormulasUseTheWorkbookCalendarAndReplayOnlyOnce(boolean date1904) throws Exception {
        try (var workbook = new XSSFWorkbook()) {
            workbook.getCTWorkbook().getWorkbookPr().setDate1904(date1904);
            var row = sheetWithHeaders(workbook, PATIENT_HEADERS).createRow(1);
            row.createCell(0).setCellValue("00000123");
            row.createCell(1).setCellFormula("A2&\"-synthetic\"");
            row.createCell(2).setCellValue("990000200001010001");
            var style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            var source = row.createCell(3);
            source.setCellValue(LocalDateTime.of(2024, 2, 27, 0, 0));
            source.setCellStyle(style);
            var admission = row.createCell(4);
            admission.setCellFormula("D2+1");
            admission.setCellStyle(style);
            workbook.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(admission);
            source.setCellValue(LocalDateTime.of(2024, 2, 28, 0, 0));
            var file = xlsx(workbook);

            var preview = patients.importPatients(file, true);
            assertThat(preview.canImport()).isTrue();
            assertThat(preview.patientWarnings().dateConflictRows()).isOne();
            assertThat(count("mr_patient")).isZero();
            assertThat(patients.importPatients(file, false).insertedRows()).isOne();
            assertThat(patients.importPatients(file, false).duplicateRows()).isOne();
            assertThat(jdbc.queryForMap("""
                    select bah, name, idcard, to_char(ruyuan, 'YYYY-MM-DD') as ruyuan, admissiontime
                    from app.mr_patient
                    """)).containsEntry("bah", "00000123").containsEntry("name", "00000123-synthetic")
                    .containsEntry("idcard", "990000200001010001").containsEntry("ruyuan", "2024-02-28")
                    .containsEntry("admissiontime", "2024-02-29 00:00:00");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void displayRoundingCannotTurnFractionsIntoValidScanMetadata(boolean dryRun) throws Exception {
        try (var workbook = new XSSFWorkbook()) {
            var sheet = sheetWithHeaders(workbook, SCAN_HEADERS);
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("7000001");
            row.createCell(1).setCellValue("10000001");
            row.createCell(3).setCellValue("synthetic");
            row.createCell(4).setCellValue("page.jpg");
            var integerStyle = workbook.createCellStyle();
            integerStyle.setDataFormat(workbook.createDataFormat().getFormat("0"));
            row.createCell(5).setCellValue(1.6);
            row.getCell(5).setCellStyle(integerStyle);
            row.createCell(6).setCellFormula("21/2");
            row.getCell(6).setCellStyle(integerStyle);

            var result = scans.importScans(xlsx(workbook), dryRun);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("field").containsExactly("btype", "filesize");
            assertThat(count("mr_scan")).isZero();
            assertThat(count("mr_archive")).isZero();
        }
    }

    private Sheet sheetWithHeaders(XSSFWorkbook workbook, String headers) {
        var sheet = workbook.createSheet();
        var header = sheet.createRow(0);
        var columns = headers.strip().split(",");
        for (int i = 0; i < columns.length; i++) {
            header.createCell(i).setCellValue(columns[i]);
        }
        return sheet;
    }

    private MockMultipartFile xlsx(XSSFWorkbook workbook) throws Exception {
        var output = new ByteArrayOutputStream();
        workbook.write(output);
        return new MockMultipartFile("file", "synthetic.xlsx", "application/octet-stream", output.toByteArray());
    }

    @Test
    void patientExportCanBeReimportedWithoutChangingIdentifiersOrText() throws Exception {
        String bah = "00000123";
        String syntheticId = "990000200001010001";
        String department = "合成科室,\"甲\"\n第二行";
        jdbc.update("insert into app.mr_patient (bah, name, idcard, department) values (?, ?, ?, ?)",
                bah, "=1+2", syntheticId, department);
        StringWriter output = new StringWriter();
        exports.exportPatients(null, output);
        assertThat(output.toString()).contains("'00000123", "'990000200001010001", "'=1+2");
        jdbc.update("delete from app.mr_patient");

        var preview = patients.importPatients(csv(output.toString()), true);
        assertThat(preview.canImport()).isTrue();
        assertThat(count("mr_patient")).isZero();
        var imported = patients.importPatients(csv(output.toString()), false);
        var repeated = patients.importPatients(csv(output.toString()), false);
        assertThat(imported.insertedRows()).isEqualTo(1);
        assertThat(repeated.insertedRows()).isZero();
        assertThat(repeated.duplicateRows()).isEqualTo(1);
        assertThat(jdbc.queryForMap("select bah, name, idcard, department from app.mr_patient"))
                .containsEntry("bah", bah).containsEntry("name", "=1+2")
                .containsEntry("idcard", syntheticId).containsEntry("department", department);
    }

    @Test
    void patientShelfOptionalAndDistinctWithoutAutomaticLink() throws Exception {
        String header = PATIENT_HEADERS.stripTrailing() + ",sjh\n";
        String row = "10000001,Synthetic,,,,,,";
        var result = patients.importPatients(csv(header + row + ",000456\n" + row + ",000457\n"), false);
        assertThat(result.canImport()).isTrue();
        assertThat(result.insertedRows()).isEqualTo(2);
        assertThat(jdbc.queryForList("select sjh from app.mr_patient order by id",String.class)).containsExactly("000456","000457");
        assertThat(jdbc.queryForObject("select count(*) from app.mr_patient where archive_id is not null",Long.class)).isZero();
        var uncertain = patients.importPatients(csv(PATIENT_HEADERS + row + "\n"), false);
        assertThat(uncertain.canImport()).isFalse();
        assertThat(uncertain.duplicateRows()).isZero();
        assertThat(uncertain.errors()).extracting("field").containsExactly("sjh");
        assertThat(patients.importPatients(csv(header+row+",000456\n"),false).insertedRows()).isZero();
        assertThat(patients.importPatients(csv(header+row+",9e5\n"),false).canImport()).isFalse();
        assertThat(count("mr_patient")).isEqualTo(2);
        StringWriter output = new StringWriter();
        exports.exportPatients(null,output);
        assertThat(output.toString()).contains("chuangwei,sjh", "'000456", "'000457").doesNotContain("archive_id");
    }

    @Autowired private com.weepwood.imgapi.service.PatientService patientEditor;
    @Autowired private com.weepwood.imgapi.mapper.SearchMapper patientMapper;

    @Test
    void legacyClockRoundTripRetainsSourceAndIsIdempotent() throws Exception {
        jdbc.update("""
                insert into app.mr_patient(bah,name,ruyuan,admissiontime,sjh) values
                ('10000921','A','2025-01-02','9:08','081000001'),
                ('10000922','B','2025-01-03','22:11:12','81000002'),
                ('10000923','C','2025-01-04','09:10:11.123','81000003')
                """);
        var output = new StringWriter();
        exports.exportPatients(null, output);
        var file = csv(output.toString());
        var check = patients.importPatients(file, true);
        assertThat(check.canImport()).isTrue();
        assertThat(check.duplicateRows()).isEqualTo(3);
        assertThat(check.patientWarnings().sourceOnlyShelfRows()).isOne();
        assertThat(check.patientWarnings().dateConflictRows()).isZero();
        assertThat(patients.importPatients(file, false).insertedRows()).isZero();
        jdbc.update("delete from app.mr_patient");
        assertThat(patients.importPatients(file, false).insertedRows()).isEqualTo(3);
        assertThat(jdbc.queryForList("select admissiontime from app.mr_patient order by bah", String.class))
                .containsExactly("9:08", "22:11:12", "09:10:11.123");
        int id = jdbc.queryForObject("select id from app.mr_patient where sjh='081000001'", Integer.class);
        var edit = new PatientUpdateRequest();
        edit.setBah("10000921");
        edit.setName("changed");
        edit.setRuyuan(java.time.LocalDate.of(2025, 1, 2));
        edit.setAdmissiontime("9:08");
        assertThat(patientEditor.update(id, edit).getAdmissiontime()).isEqualTo("9:08");
        edit.setRuyuan(null);
        assertThatThrownBy(() -> patientEditor.update(id, edit))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("入院日期");
        assertThat(jdbc.queryForObject("select admissiontime from app.mr_patient where id=?", String.class, id))
                .isEqualTo("9:08");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void flagCrossDayAndRejectInvalidClocksWithoutWritingAnyPatient(boolean dryRun) throws Exception {
        var result = patients.importPatients(csv(PATIENT_HEADERS
                + "10001111,A,,2026-01-01,08:05,,,\n"
                + "10001112,B,,2026-01-01,2025-12-31 23:43,,,\n"
                + "10001113,C,,,09:15,,,\n"
                + "10001114,D,,2026-01-01,24:00,,,\n"
                + "10001115,E,,2026-01-01,09:60:03,,,\n"), dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.patientWarnings().dateConflictRows()).isOne();
        assertThat(result.errorRows()).isEqualTo(3);
        assertThat(result.errors()).extracting("rowNumber").containsExactly(4, 5, 6);
        assertThat(result.errors()).extracting("field").containsOnly("admissiontime");
        assertThat(count("mr_patient")).isZero();
    }

    @Test
    void editsKeepSameRegistrationReimportableInBothShelfDirections() throws Exception {
        String header = PATIENT_HEADERS.stripTrailing() + ",sjh\n";
        String row = "10073219,Synthetic,,,,,,,";
        var original = csv(header + row + "456\n" + row + "457\n" + "10073219,Other,,,,,,,\n");
        assertThat(patients.importPatients(original, false).insertedRows()).isEqualTo(3);
        var request = new PatientUpdateRequest();
        request.setBah("10073219");
        request.setName("Synthetic");
        request.setSjh("");
        assertThatThrownBy(() -> patientEditor.update(2, request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("上架号");
        request.setSjh("458");
        assertThat(patientEditor.update(2, request).getSjh()).isEqualTo("458");
        request.setName("Other");
        assertThatThrownBy(() -> patientEditor.update(2, request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("上架号");
        request.setName("Synthetic");
        request.setSjh("456");
        assertThatThrownBy(() -> patientEditor.update(2, request))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("完全重复");

        var output = new StringWriter();
        exports.exportPatients("10073219", output);
        jdbc.update("delete from mr_patient");
        var exported = csv(output.toString());
        assertThat(patients.importPatients(exported, true).canImport()).isTrue();
        assertThat(patients.importPatients(exported, false).insertedRows()).isEqualTo(3);
        assertThat(jdbc.queryForList("select sjh from mr_patient order by sjh", String.class))
                .containsExactly("456", "458", null);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void patientImportAndEditRecheckAfterCompetingCommit(boolean editFirst,
            @Autowired PlatformTransactionManager transactions) throws Exception {
        String header = PATIENT_HEADERS.stripTrailing() + ",sjh\n";
        String row = "10073111,Synthetic,,,,,,,";
        assertThat(patients.importPatients(csv(header + row + "411\n"), false).insertedRows()).isOne();
        var before = patientEditor.listPatients(1, 10, "10073111").getList().getFirst();
        var request = new PatientUpdateRequest();
        request.setBah(before.bah());
        request.setName(before.name());
        request.setExpectedVersion(before.editVersion());
        request.setSjh("");
        var incoming = csv(header + row + "412\n10073112,Independent,,,,,,,500\n");
        assertThat(patients.importPatients(incoming, true).canImport()).isTrue();

        Callable<Void> edit = () -> {
            if (editFirst) assertThat(patientEditor.update(before.id(), request).getSjh()).isNull();
            else assertThatThrownBy(() -> patientEditor.update(before.id(), request))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("上架号");
            return null;
        };
        Callable<Void> upload = () -> {
            var result = patients.importPatients(incoming, false);
            assertThat(result.canImport()).isEqualTo(!editFirst);
            assertThat(result.insertedRows()).isEqualTo(editFirst ? 0 : 2);
            if (editFirst) assertThat(result.errors()).extracting("field").containsExactly("sjh");
            return null;
        };
        try (var executor = Executors.newSingleThreadExecutor()) {
            var owner = transactions.getTransaction(null);
            try {
                (editFirst ? edit : upload).call();
                var waiter = executor.submit(editFirst ? upload : edit);
                // Observe a real wait on the first transaction, never infer it from elapsed time.
                org.awaitility.Awaitility.await().pollInSameThread().atMost(5, TimeUnit.SECONDS)
                        .until(() -> waiter.isDone() || jdbc.queryForObject("""
                                select exists(select 1 from pg_locks where not granted
                                    and pg_backend_pid() = any(pg_blocking_pids(pid)))
                                """, Boolean.class));
                assertThat(waiter.isDone()).as("second writer must wait for the first").isFalse();
                transactions.commit(owner);
                waiter.get(10, TimeUnit.SECONDS);
            } finally {
                if (!owner.isCompleted()) transactions.rollback(owner);
            }
            assertThat(count("mr_patient")).isEqualTo(editFirst ? 1 : 3);
            assertThat(patients.importPatients(incoming, true).canImport()).isEqualTo(!editFirst);
        } finally {
            jdbc.update("delete from mr_patient where bah in ('10073111','10073112')");
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void fixedSnapshotCannotBeUsedForPatientImportOrEdit(@Autowired PlatformTransactionManager manager) {
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.update("insert into app.mr_patient(bah,name) values ('73111','Synthetic')");
            int id = jdbc.queryForObject("select id from app.mr_patient where bah='73111'", Integer.class);
            var edit = new PatientUpdateRequest();
            edit.setBah("73111");
            edit.setName("Changed");
            assertThatThrownBy(() -> patientEditor.update(id, edit))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("READ COMMITTED");
            assertThatThrownBy(() -> patients.importPatients(csv(PATIENT_HEADERS + "73112,Second,,,,,,\n"), false))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("READ COMMITTED");
            assertThat(jdbc.queryForList("select name from app.mr_patient", String.class)).containsExactly("Synthetic");
        });
    }

    @Test
    void oldPatientFormCannotOverwriteAnotherDepartment() {
        Integer id = jdbc.queryForObject("insert into app.mr_patient(bah,department) values ('10008871','first') returning id", Integer.class);
        var request = new com.weepwood.imgapi.dto.req.PatientUpdateRequest();
        request.setBah("10008871");
        request.setDepartment("draft");
        String version = patientEditor.listPatients(1, 10, "10008871").getList().getFirst().editVersion();
        assertThat(version).matches("[0-9a-f]{64}");
        var exported = patientEditor.forExport("10008871");
        assertThat(exported).hasSize(1);
        assertThat(exported.getFirst().getEditVersion()).isNull();
        request.setExpectedVersion(version);
        jdbc.update("update app.mr_patient set department='second' where id=?", id);
        assertThatThrownBy(() -> patientEditor.update(id, request))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(409));
        var current = patientMapper.findPatientById(id);
        assertThat(current.getDepartment()).isEqualTo("second");
        assertThat(current.getEditVersion()).isNotEqualTo(version);
        request.setExpectedVersion(current.getEditVersion());
        request.setAdmissiontime("2024/2/29 9:30");
        var saved = patientEditor.update(id, request);
        assertThat(saved.getAdmissiontime()).isEqualTo("2024-02-29 09:30:00");
        assertThat(saved.getDepartment()).isEqualTo("draft");
        assertThat(saved.getEditVersion()).isNotEqualTo(current.getEditVersion());
    }

    @Test
    void patientEditPreservesOmittedShelfAndRejectsLinkedRecord() {
        Integer id = jdbc.queryForObject("insert into app.mr_patient(bah,sjh) values ('10000001','000456') returning id",Integer.class);
        var request = new com.weepwood.imgapi.dto.req.PatientUpdateRequest();
        request.setBah("10000001");
        assertThat(patientEditor.update(id,request).getSjh()).isEqualTo("000456");
        request.setSjh("000457");
        assertThat(patientEditor.update(id,request).getSjh()).isEqualTo("000457");
        request.setSjh("9223372036854775808");
        assertThatThrownBy(()->patientEditor.update(id,request)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("上架号");
        request.setSjh("");
        assertThat(patientEditor.update(id,request).getSjh()).isNull();
        Long archive = jdbc.queryForObject("insert into app.mr_archive(bah,sjh) values ('10000001','457') returning id",Long.class);
        jdbc.update("update app.mr_patient set archive_id=?,sjh='000457' where id=?",archive,id);
        assertThat(patientMapper.findPatientByIdForUpdate(id).getArchiveId()).isEqualTo(archive);
        String snapshot=jdbc.queryForObject("select to_jsonb(p)::text from app.mr_patient p where id=?",String.class,id);
        assertThatThrownBy(()->patientEditor.update(id,request)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("关联");
        var row = patientMapper.findPatientById(id);
        row.setSjh("000458");
        assertThat(patientMapper.updatePatient(row)).isZero();
        assertThat(jdbc.queryForObject("select to_jsonb(p)::text from app.mr_patient p where id=?",String.class,id)).isEqualTo(snapshot);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void firstStatisticsRegistrationCannotRewritePaddedMasterBah(boolean preview) throws Exception {
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('00000781','781')");
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "782,C01,U01,2026-01-02,synthetic,10,782,other,,,\n"
                + "781,C01,U01,2026-01-02,synthetic,12,781,alias,,,\n"),preview);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(3);
        assertThat(result.errors().getFirst().value()).isEmpty();
        assertThat(count("mr_statistics")).isZero();
        assertThat(jdbc.queryForObject("SELECT bah FROM app.mr_archive",String.class)).isEqualTo("00000781");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void statisticsCannotChooseAmongRepeatedRegistrations(boolean preview) throws Exception {
        jdbc.update("INSERT INTO app.mr_statistics(bah,sjh,pages) VALUES ('783','783',1),('783','783',2)");
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "783,C01,U01,2026-01-02,synthetic,12,783,duplicate,,,\n"),preview);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(2);
        assertThat(jdbc.queryForList("SELECT pages FROM app.mr_statistics ORDER BY pages",Integer.class))
                .containsExactly(1,2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void partialStatisticsChangeCannotRepublishDivergentMasterFields(boolean preview) throws Exception {
        String original = "786,C01,U01,2026-01-02,synthetic,12,786,first,dept,P01,2026-01-01\n";
        assertThat(statistics.importStatistics(csv(STATISTICS_HEADERS + original), false).insertedRows()).isOne();
        jdbc.update("UPDATE app.mr_archive SET patient_name='reviewed' WHERE sjh='786'");
        var before = jdbc.queryForMap("SELECT * FROM app.mr_archive WHERE sjh='786'");
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "787,C01,U01,2026-01-02,synthetic,12,787,other,,,\n"
                + original.replace(",12,", ",13,")), preview);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(3);
        assertThat(result.errors().getFirst().value()).isEmpty();
        assertThat(count("mr_statistics")).isOne();
        assertThat(count("mr_archive")).isOne();
        assertThat(jdbc.queryForObject("SELECT pages FROM app.mr_statistics", Integer.class)).isEqualTo(12);
        assertThat(jdbc.queryForMap("SELECT * FROM app.mr_archive WHERE sjh='786'")).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void firstRegistrationMustNotReplaceExistingMasterMetadata(boolean preview) throws Exception {
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh,page_count) VALUES ('788','788',44)");
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "788,C01,U01,2026-01-02,synthetic,12,788,first,,,\n"), preview);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(2);
        assertThat(count("mr_statistics")).isZero();
        assertThat(jdbc.queryForObject("SELECT page_count FROM app.mr_archive", Integer.class)).isEqualTo(44);
    }

    @Test
    void eachProjectionFieldIndependentlyBlocksFirstRegistration() throws Exception {
        jdbc.update("""
                INSERT INTO app.mr_archive(bah,sjh,patient_id,patient_name,inpatient_department,
                        device_id,operator_no,archive_type,archive_date,discharge_date,page_count)
                SELECT n::text,n::text,
                       CASE WHEN n=801 THEN 'otherId' END, CASE WHEN n=802 THEN 'otherName' END,
                       CASE WHEN n=803 THEN 'otherDept' END, CASE WHEN n=804 THEN 'otherDevice' END,
                       CASE WHEN n=805 THEN 'otherOperator' END, CASE WHEN n=806 THEN 'otherType' END,
                       CASE WHEN n=807 THEN date '2026-02-01' END,
                       CASE WHEN n=808 THEN date '2026-01-31' END, CASE WHEN n=809 THEN 44 END
                FROM generate_series(801,809) n
                """);
        StringBuilder file = new StringBuilder(STATISTICS_HEADERS);
        for (int n = 801; n <= 809; n++) {
            file.append(n).append(",C01,U01,2026-01-02,synthetic,12,").append(n)
                    .append(",first,dept,P01,2026-01-01\n");
        }
        var result = statistics.importStatistics(csv(file.toString()), false);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(2,3,4,5,6,7,8,9,10);
        assertThat(count("mr_statistics")).isZero();
    }

    @Test
    void correctionMatchingMasterAndNullInputDoNotOverwriteReviewedFields() throws Exception {
        String original = "789,C01,U01,2026-01-02,synthetic,12,789,first,dept,P01,2026-01-01\n";
        assertThat(statistics.importStatistics(csv(STATISTICS_HEADERS + original), false).insertedRows()).isOne();
        jdbc.update("UPDATE app.mr_archive SET patient_name='reviewed', device_id='verified' WHERE sjh='789'");
        String corrected = "789,,U01,2026-01-02,synthetic,13,789,reviewed,dept,P01,2026-01-01\n";
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS + corrected), false);
        assertThat(result.canImport()).isTrue();
        assertThat(result.updatedRows()).isOne();
        assertThat(jdbc.queryForMap("SELECT patient_name,device_id,page_count FROM app.mr_archive"))
                .containsEntry("patient_name", "reviewed").containsEntry("device_id", "verified")
                .containsEntry("page_count", 13);
        assertThat(jdbc.queryForMap("SELECT patientname,cid FROM app.mr_statistics"))
                .containsEntry("patientname", "reviewed").containsEntry("cid", null);
    }

    @Test
    void identicalStatisticsReplayDoesNotOverwriteLaterMasterCorrections() throws Exception {
        String first = "784,C01,U01,2026-01-02,synthetic,12,784,first,,,\n";
        String second = "785,C02,U02,2026-01-02,synthetic,13,785,second,,,\n";
        assertThat(statistics.importStatistics(csv(STATISTICS_HEADERS+first+second),false).insertedRows()).isEqualTo(2);
        jdbc.update("UPDATE app.mr_archive SET patient_name='reviewed',updated_at='2001-01-01' WHERE sjh='784'");
        var before = jdbc.queryForMap("SELECT * FROM app.mr_archive WHERE sjh='784'");
        var mixed = csv(STATISTICS_HEADERS + first + first + second.replace(",13,", ",14,"));
        var plan = statistics.importStatistics(mixed, true);
        assertThat(plan.matchedRows()).isEqualTo(2);
        assertThat(plan.changedRows()).isOne();
        assertThat(plan.duplicateRows()).isOne();
        assertThat(jdbc.queryForObject("SELECT pages FROM app.mr_statistics WHERE sjh='785'", Integer.class)).isEqualTo(13);
        var replay = statistics.importStatistics(mixed, false);
        assertThat(replay.updatedRows()).isEqualTo(2);
        assertThat(replay.matchedRows()).isEqualTo(plan.matchedRows());
        assertThat(replay.changedRows()).isEqualTo(plan.changedRows());
        assertThat(replay.duplicateRows()).isOne();
        assertThat(jdbc.queryForMap("SELECT * FROM app.mr_archive WHERE sjh='784'")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT pages FROM app.mr_statistics WHERE sjh='785'",Integer.class)).isEqualTo(14);
    }

    private static final String SCAN_HEADERS = "sjh,bah,brxh,folder,filename,btype,filesize\n";
    private static final String PADDED_PAGES = "00000721,721,,synthetic,first.jpg,1,10\n"
            + "00000721,00000721,,synthetic,second.jpg,1,10\n";

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aliasesCannotChooseARawBahForNewOrIncompleteMaster(boolean dryRun) throws Exception {
        jdbc.update("INSERT INTO app.mr_archive(sjh) VALUES ('00000722')");
        var result = scans.importScans(csv(SCAN_HEADERS + PADDED_PAGES
                + "00000722,00000722,,synthetic,third.jpg,1,10\n"
                + "00000722,722,,synthetic,fourth.jpg,1,10\n"
                + "00000723,723,,synthetic,ok.jpg,1,10\n"), dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(2,3,4,5);
        assertThat(result.errors()).allSatisfy(e -> assertThat(e.value()).isEmpty());
        assertThat(count("mr_archive")).isOne();
        assertThat(jdbc.queryForObject("SELECT bah FROM app.mr_archive",String.class)).isNull();
        assertThat(count("mr_scan")).isZero();
    }

    @Test
    void establishedMasterPreservesItsRawBahAndRevisionAcrossImports() throws Exception {
        var original = jdbc.queryForMap("""
                INSERT INTO app.mr_archive(sjh,bah,updated_at) VALUES ('00000721','0721','2001-01-01')
                RETURNING id,bah,updated_at
                """);
        var pages = csv(SCAN_HEADERS + PADDED_PAGES);
        assertThat(scans.importScans(pages,true).canImport()).isTrue();
        assertThat(scans.importScans(pages,false).insertedRows()).isEqualTo(2);
        assertThat(scans.importScans(pages,false).duplicateRows()).isEqualTo(2);
        var box = csv("bah,sjh,box_no,expected_box_no,status,remark\n721,00000721,A,A,NORMAL,\n");
        assertThat(boxes.importArchiveBoxes(box,false).insertedRows()).isOne();
        assertThat(jdbc.queryForMap("SELECT id,bah,updated_at FROM app.mr_archive")).isEqualTo(original);
        assertThat(jdbc.queryForList("SELECT bah FROM app.mr_scan ORDER BY filename",String.class))
                .containsExactly("721","00000721");
        assertThat(jdbc.queryForList("SELECT archive_id FROM app.mr_scan UNION SELECT archive_id FROM app.mr_archive_box_record",Long.class))
                .containsExactly((Long)original.get("id"));
    }

    @Test
    void oneObservedRawBahCanFillAnEmptyMasterWithoutRewritingPages() throws Exception {
        jdbc.update("INSERT INTO app.mr_archive(sjh) VALUES ('00000724')");
        var pages = csv(SCAN_HEADERS + "00000724,,,synthetic,first.jpg,1,10\n"
                + "00000724,00724,,synthetic,second.jpg,1,10\n"
                + "00000724,00724,,synthetic,third.jpg,1,10\n"
                + "00000725,,,synthetic,last.jpg,1,10\n");
        assertThat(scans.importScans(pages,false).insertedRows()).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT bah FROM app.mr_archive ORDER BY sjh",String.class))
                .containsExactly("00724",null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_scan WHERE bah IS NULL AND archive_id IS NOT NULL",Long.class)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sameFilePathCannotMoveAnImageToANewMaster(boolean dryRun) throws Exception {
        String header = "sjh,bah,brxh,folder,filename,btype,filesize\n";
        assertThat(scans.importScans(csv(header+"7000001,10000001,,synthetic,page.jpg,1,10\n"),false).insertedRows()).isOne();
        var before = jdbc.queryForMap("SELECT archive_id,bah,sjh,btype,file_size FROM app.mr_scan");
        var result = scans.importScans(csv(header+"7000002,10000002,,synthetic,new.jpg,1,10\n"
                +"7000003,10000003,,synthetic,page.jpg,2,20\n"),dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(3);
        assertThat(result.errors().getFirst().value()).isEmpty();
        assertThat(count("mr_archive")).isOne();
        assertThat(jdbc.queryForMap("SELECT archive_id,bah,sjh,btype,file_size FROM app.mr_scan")).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void boxImportCannotReplaceAnExistingForeignLink(boolean dryRun) throws Exception {
        long other = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000001','7000001') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000002','7000002')");
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,sjh,box_no) VALUES ('10000002','7000002','A')");
        LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive_box_record SET archive_id=?",other);
        var result = boxes.importArchiveBoxes(csv("bah,sjh,box_no,expected_box_no,status,remark\n"
                +"10000003,7000003,C,C,NORMAL,\n10000002,7000002,B,B,NORMAL,\n"),dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(3);
        assertThat(result.errors().getFirst().value()).isEmpty();
        assertThat(count("mr_archive")).isEqualTo(2);
        assertThat(jdbc.queryForMap("SELECT archive_id,box_no FROM app.mr_archive_box_record"))
                .containsEntry("archive_id",other).containsEntry("box_no","A");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void allImportsRefuseLowNumberAlreadyClaimedWithAnInconsistentShelf(boolean dryRun) throws Exception {
        jdbc.update("insert into app.mr_archive(bah,sjh) values ('00007371','7372'), ('00007373','7374'), ('00007375','7376')");
        var scan = scans.importScans(csv("sjh,bah,brxh,folder,filename,btype,filesize\n"
                + "8001,10008001,,synthetic,1.jpg,0,10\n7371,10007371,,synthetic,2.jpg,0,10\n"),dryRun);
        var box = boxes.importArchiveBoxes(csv("bah,sjh,box_no,expected_box_no,status,remark\n"
                + "10008002,8002,A,A,NORMAL,\n10007373,7373,B,B,NORMAL,\n"),dryRun);
        var stat = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "10008003,C01,U01,2024-02-29,synthetic,1,8003,first,,,\n"
                + "10007375,C02,U02,2024-02-29,synthetic,1,7375,second,,,\n"),dryRun);
        for (var result : java.util.List.of(scan,box,stat)) {
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("rowNumber").containsExactly(3);
            assertThat(result.errors().getFirst().value()).isEmpty();
        }
        assertThat(count("mr_archive")).isEqualTo(3);
        for (String table : java.util.List.of("mr_scan","mr_archive_box_record","mr_statistics")) {
            assertThat(count(table)).as(table).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void implicitShelfCollisionAlsoStopsRowsWithoutAnExactLegacyTarget(boolean dryRun) throws Exception {
        LegacyArchiveRows.update(jdbc, "insert into app.mr_archive(bah,sjh) values ('10007426','00007426'),('10007427','7427'),('07427',null)");
        var scan = scans.importScans(csv("sjh,bah,brxh,folder,filename,btype,filesize\n,7426,,synthetic,1.jpg,0,10\n"), dryRun);
        var box = boxes.importArchiveBoxes(csv("bah,sjh,box_no,expected_box_no,status,remark\n7427,,A,A,NORMAL,\n"), dryRun);
        for (var result : java.util.List.of(scan, box)) {
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("rowNumber").containsExactly(2);
        }
        assertThat(count("mr_scan")).isZero();
        assertThat(count("mr_archive_box_record")).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void implicitLowShelfMustAgreeWithCanonicalResolution(boolean dryRun) throws Exception {
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('7421',NULL),('10000421','00007421')");
        var scan = scans.importScans(csv("sjh,bah,brxh,folder,filename,btype,filesize\n,7421,,synthetic,1.jpg,0,10\n"),dryRun);
        var box = boxes.importArchiveBoxes(csv("bah,sjh,box_no,expected_box_no,status,remark\n7421,,A,A,NORMAL,\n"),dryRun);
        for (var result : java.util.List.of(scan,box)) {
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("rowNumber").containsExactly(2);
        }
        assertThat(count("mr_scan")).isZero();
        assertThat(count("mr_archive_box_record")).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void newStatisticsAnchorCannotDuplicateAnImplicitOrExplicitShelf(boolean dryRun) throws Exception {
        jdbc.update("INSERT INTO app.mr_archive(bah) VALUES ('8421')");
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000422','8422')");
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "00008421,C01,U01,2024-02-29,合成病案,1,,合成患者,,,\n"
                + "8422,C01,U01,2024-02-29,合成病案,1,,合成患者,,,\n"),dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(2,3);
        assertThat(count("mr_statistics")).isZero();
        assertThat(count("mr_archive")).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void existingIdentityCannotBeReplacedByStatisticsOrDuplicatedByImport(boolean dryRun) throws Exception {
        jdbc.update("INSERT INTO app.mr_statistics(bah,sjh,pages) VALUES ('10000421','00008421',2)");
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "10000422,C01,U01,2024-02-29,合成病案,1,00008421,合成患者,,,\n"), dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).singleElement().satisfies(error -> assertThat(error.rowNumber()).isEqualTo(2));
        assertThat(jdbc.queryForObject("SELECT bah FROM app.mr_archive",String.class)).isEqualTo("10000421");
        assertThat(jdbc.queryForObject("SELECT pages FROM app.mr_statistics",Integer.class)).isEqualTo(2);
        var scan = scans.importScans(csv("sjh,bah,brxh,folder,filename,btype,filesize\n8421,10000421,,synthetic,1.jpg,0,10\n"),dryRun);
        var box = boxes.importArchiveBoxes(csv("bah,sjh,box_no,expected_box_no,status,remark\n10000421,8421,A,A,NORMAL,\n"),dryRun);
        assertThat(scan.canImport()).isFalse();
        assertThat(box.canImport()).isFalse();
        assertThat(count("mr_scan")).isZero();
        assertThat(count("mr_archive_box_record")).isZero();
        assertThat(count("mr_archive")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsEntirePatientFileWithInvalidDate(boolean dryRun) throws Exception {
        var result = patients.importPatients(csv(PATIENT_HEADERS
                + "TEST001,合成患者,,2024-02-29,2024-02-29 12:00,,,\n"
                + "TEST002,合成患者,,2026-02-29,2026-01-01 24:00,,,\n"), dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("field").contains("ruyuan", "admissiontime");
        assertThat(count("mr_patient")).isZero();
    }

    @Test
    void importValidatesTimeSuffixAndKeepsSourceCalendarDay() throws Exception {
        var valid = patients.importPatients(csv(PATIENT_HEADERS
                + "931,Synthetic,,2024/2/29T23:59:59.123-05:00,,,,\n"), false);
        assertThat(valid.insertedRows()).isOne();
        assertThat(jdbc.queryForObject("select ruyuan::text from app.mr_patient", String.class)).isEqualTo("2024-02-29");
        var invalid = patients.importPatients(csv(PATIENT_HEADERS
                + "932,Synthetic,,2024-02-29 12:31garbage,,,,\n"), false);
        assertThat(invalid.errors()).extracting("field").containsExactly("ruyuan");
        assertThat(count("mr_patient")).isOne();
        var batch = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "933,C01,U01,2024.2.29 9:05:01,synthetic,12,933,test,,,2024-02-29T24:00\n"), false);
        assertThat(batch.errors()).extracting("field").containsExactly("dischargedate");
        assertThat(count("mr_statistics")).isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void statisticsCommitRechecksCompetingMasterChangeAfterPreview(
            @Autowired PlatformTransactionManager transactions) throws Exception {
        var upload = csv(STATISTICS_HEADERS
                + "891,C01,U01,2024.2.29,synthetic,11,891,first,,,\n"
                + "892,C01,U01,2024.2.29,synthetic,12,892,new,,,\n");
        jdbc.update("""
                insert into app.mr_statistics(bah,cid,openerno,date,type,pages,sjh,patientname)
                values ('891','C01','U01','2024.2.29','synthetic',10,'891','first')
                """);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var preview = statistics.importStatistics(upload, true);
            assertThat(preview.changedRows()).isOne();
            assertThat(preview.insertedRows()).isOne();
            var owner = transactions.getTransaction(null);
            try {
                jdbc.update("update app.mr_archive set patient_name='reviewed' where sjh='891'");
                var waiting = pool.submit(() -> statistics.importStatistics(upload, false));
                org.awaitility.Awaitility.await().pollInSameThread().atMost(5, TimeUnit.SECONDS)
                        .until(() -> waiting.isDone() || jdbc.queryForObject("""
                                select exists(select from pg_locks where not granted
                                    and pg_backend_pid() = any(pg_blocking_pids(pid)))
                                """, Boolean.class));
                assertThat(waiting.isDone()).isFalse();
                transactions.commit(owner);
                var result = waiting.get(10, TimeUnit.SECONDS);
                assertThat(result.canImport()).isFalse();
                assertThat(result.errors()).extracting("rowNumber").containsExactly(2);
                assertThat(count("mr_archive")).isOne();
                assertThat(count("mr_statistics")).isOne();
                assertThat(jdbc.queryForObject("select patient_name from mr_archive", String.class)).isEqualTo("reviewed");
                assertThat(jdbc.queryForObject("select pages from mr_statistics", Integer.class)).isEqualTo(10);
            } finally {
                if (!owner.isCompleted()) transactions.rollback(owner);
            }
        } finally {
            jdbc.update("delete from mr_statistics where sjh in ('891','892')");
            jdbc.update("delete from mr_archive where sjh in ('891','892')");
        }
    }

    @Test
    void mixedStatisticsReplayDoesNotTreatUnparseableDatesAsBlank() throws Exception {
        String noShelf = "941,C01,U01,,synthetic,12,,first,,,\n";
        String shelf = "942,C02,U02,,synthetic,13,942,second,,,\n";
        String fresh = "943,C03,U03,2024-02-29,synthetic,14,943,third,,,\n";
        var original = csv(STATISTICS_HEADERS + noShelf + shelf);
        assertThat(statistics.importStatistics(original, false).insertedRows()).isEqualTo(2);
        var replay = statistics.importStatistics(original, false);
        assertThat(replay.duplicateRows()).isOne();
        assertThat(replay.matchedRows()).isOne();
        assertThat(replay.changedRows()).isZero();
        // One clean and one damaged historical anchor match the same input without a shelf.
        LegacyArchiveRows.update(jdbc, "insert into app.mr_statistics(bah,cid,openerno,date,type,pages,patientname) "
                + "values ('941','C01','U01','2026-02-30','synthetic',12,'first')");
        jdbc.update("update app.mr_statistics set dischargedate='unreadable' where sjh='942'");
        var before = jdbc.queryForList("select * from app.mr_statistics order by id");
        var masters = jdbc.queryForList("select * from app.mr_archive order by id");
        for (boolean preview : new boolean[]{true, false}) {
            var result = statistics.importStatistics(csv(STATISTICS_HEADERS + fresh + noShelf + shelf), preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("rowNumber").containsExactly(3, 4);
            assertThat(result.errors()).extracting("field").containsOnly("date/dischargedate");
            assertThat(jdbc.queryForList("select * from app.mr_statistics order by id")).isEqualTo(before);
            assertThat(jdbc.queryForList("select * from app.mr_archive order by id")).isEqualTo(masters);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsEntireStatisticsFileWithInvalidDate(boolean dryRun) throws Exception {
        var result = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "101,C01,U01,2024-02-29,合成病案,1,901,合成患者,,,\n"
                + "102,C01,U01,2026-02-30,合成病案,1,902,合成患者,,,\n"), dryRun);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.rowNumber()).isEqualTo(3);
            assertThat(error.field()).isEqualTo("date");
        });
        assertThat(count("mr_statistics")).isZero();
        assertThat(count("mr_archive")).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingCsvCellRejectsEveryBatchAndPreservesExistingRegistration(boolean dryRun) throws Exception {
        String old = "902,C02,U02,2026-01-03,synthetic,12,902,original,dept,P002,2026-01-04\n";
        assertThat(statistics.importStatistics(csv(STATISTICS_HEADERS + old), false).insertedRows()).isOne();
        var registrations = jdbc.queryForList("select * from app.mr_statistics");
        var masters = jdbc.queryForList("select * from app.mr_archive");

        // 第一条有显式空列。第二条少一个分隔符，即使命中已有登记也不得把末列清空。
        var patient = patients.importPatients(csv(PATIENT_HEADERS
                + "901,first,,,,,,\n902,second,,,,,\n"), dryRun);
        assertThat(patient.canImport()).isFalse();
        assertThat(patient.errors()).singleElement().satisfies(error -> {
            assertThat(error.rowNumber()).isEqualTo(3);
            assertThat(error.field()).isEqualTo("row");
            assertThat(error.message()).contains("表头 8 列，实际 7 列");
            assertThat(error.value()).isEmpty();
        });

        var registration = statistics.importStatistics(csv(STATISTICS_HEADERS
                + "901,C01,U01,2026-01-02,synthetic,1,901,first,,,\n"
                + "902,C02,U02,2026-01-03,synthetic,20,902,changed,dept,P002\n"), dryRun);
        var box = boxes.importArchiveBoxes(csv("bah,sjh,box_no,expected_box_no,status,remark\n"
                + "901,901,A,A,NORMAL,\n902,902,B,B,NORMAL\n"), dryRun);
        var scan = scans.importScans(csv("sjh,bah,brxh,folder,filename,btype,filesize\n"
                + "901,901,,synthetic,1.jpg,0,10\n902,902,,synthetic,2.jpg,0\n"), dryRun);
        for (var result : java.util.List.of(registration, box, scan)) {
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).singleElement().satisfies(error -> {
                assertThat(error.rowNumber()).isEqualTo(3);
                assertThat(error.field()).isEqualTo("row");
                assertThat(error.message()).contains("列数不一致");
                assertThat(error.value()).isEmpty();
            });
        }
        for (String table : new String[]{"mr_patient", "mr_archive_box_record", "mr_scan"}) {
            assertThat(count(table)).as(table).isZero();
        }
        assertThat(jdbc.queryForList("select * from app.mr_statistics")).isEqualTo(registrations);
        assertThat(jdbc.queryForList("select * from app.mr_archive")).isEqualTo(masters);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsExtraColumnsForEveryImportWithoutWriting(boolean dryRun) {
        assertThatThrownBy(() -> patients.importPatients(csv(PATIENT_HEADERS
                + "TEST001,合成患者,,,,,,,extra\n"), dryRun)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> statistics.importStatistics(csv(STATISTICS_HEADERS
                + "101,C01,U01,2024-02-29,合成病案,1,901,合成患者,,,,extra\n"), dryRun))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> boxes.importArchiveBoxes(csv(
                "bah,sjh,box_no,expected_box_no,status,remark\n101,901,A,A,NORMAL,,extra\n"), dryRun))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scans.importScans(csv(
                "sjh,bah,brxh,folder,filename,btype,filesize\n901,101,,synthetic,1.jpg,0,10,extra\n"), dryRun))
                .isInstanceOf(IllegalArgumentException.class);
        for (String table : new String[]{"mr_patient", "mr_statistics", "mr_archive_box_record", "mr_scan", "mr_archive"}) {
            assertThat(count(table)).as(table).isZero();
        }
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from app." + table, Long.class);
    }

    private MockMultipartFile csv(String content) {
        return new MockMultipartFile("file", "synthetic.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }
}
