package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.ArchiveBoxDataExchangeService;
import com.weepwood.imgapi.service.PatientImportService;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.StatisticsDataExchangeService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MybatisTest
@Import({
        TabularImportFileReader.class,
        ArchiveBoxDataExchangeService.class,
        ScanDataExchangeService.class,
        PatientImportService.class,
        StatisticsDataExchangeService.class
})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DisplayName("病案号与上架号导入边界 PostgreSQL 16 集成测试")
class MedicalRecordImportBoundaryPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.weepwood.imgapi.security.MedicalAccess importAccess;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private org.springframework.cache.CacheManager cacheManager;


    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StatisticsDataExchangeService statisticsDataExchangeService;

    @Autowired
    private ScanDataExchangeService scanDataExchangeService;

    @Autowired
    private ArchiveBoxDataExchangeService archiveBoxDataExchangeService;

    @Autowired
    private PatientImportService patients;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetTables() {
        jdbcTemplate.execute("""
                truncate table app.mr_archive_box_record, app.mr_scan,
                               app.mr_patient, app.mr_statistics, app.mr_archive
                restart identity cascade
                """);
    }

    @Test
    @DisplayName("高位病案号必须提供上架号且校验失败时不写入数据库")
    void requiresSjhForHighMedicalRecordNumberWithoutPartialWrites() throws Exception {
        DataExchangeImportResult lowBah = statisticsDataExchangeService.importStatistics(
                statisticsCsv("low-bah.csv", "9999999", ""),
                false
        );

        assertThat(lowBah.canImport()).isTrue();
        assertThat(lowBah.insertedRows()).isEqualTo(1);
        assertThat(count("select count(*) from app.mr_statistics")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select bah from app.mr_statistics",
                String.class
        )).isEqualTo("9999999");

        DataExchangeImportResult rejectedHighBah = statisticsDataExchangeService.importStatistics(
                statisticsCsv("high-bah-missing-sjh.csv", "10000000", ""),
                false
        );

        assertThat(rejectedHighBah.canImport()).isFalse();
        assertThat(rejectedHighBah.errorRows()).isEqualTo(1);
        assertThat(rejectedHighBah.errors()).singleElement().satisfies(error -> {
            assertThat(error.field()).isEqualTo("sjh");
            assertThat(error.message()).contains("必须同时提供上架号");
            assertThat(error.value()).isEqualTo("10000000");
        });
        assertThat(count("select count(*) from app.mr_statistics")).isEqualTo(1);
        assertThat(count("select count(*) from app.mr_archive")).isEqualTo(1);

        DataExchangeImportResult acceptedHighBah = statisticsDataExchangeService.importStatistics(
                statisticsCsv("high-bah-with-sjh.csv", "10000000", "20000001"),
                false
        );

        assertThat(acceptedHighBah.canImport()).isTrue();
        assertThat(acceptedHighBah.insertedRows()).isEqualTo(1);
        assertThat(count("select count(*) from app.mr_statistics")).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_archive")).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from app.mr_statistics where bah = '10000000' and sjh = '20000001'",
                Long.class
        )).isEqualTo(1L);
    }

    @Test
    void scanFileConflictDoesNotCreateArchivesOrScans() throws Exception {
        var conflicting = csv("""
                sjh,bah,brxh,folder,filename,btype,filesize
                20000001,10000001,1,synthetic,1.jpg,1,100
                20000001,10000002,2,synthetic,2.jpg,1,100
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = scanDataExchangeService.importScans(conflicting, preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errorRows()).isEqualTo(2);
            assertThat(result.errors()).allSatisfy(error -> assertThat(error.value()).isEmpty());
            assertThat(count("select count(*) from app.mr_archive")).isZero();
            assertThat(count("select count(*) from app.mr_scan")).isZero();
        }

        var valid = scanDataExchangeService.importScans(csv("""
                sjh,bah,brxh,folder,filename,btype,filesize
                20000001,10000001,1,synthetic,1.jpg,1,100
                20000002,10000001,2,synthetic,2.jpg,1,100
                """), false);
        assertThat(valid.canImport()).isTrue();
        assertThat(valid.insertedRows()).isEqualTo(2);
        assertThat(count("select count(distinct archive_id) from app.mr_scan")).isEqualTo(2);
    }

    @Test
    void boxFileShelfAliasesDoNotCreateCompetingArchives() throws Exception {
        var aliases = csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                10000001,20000001,1,1,NORMAL,
                10000001,020000001,2,2,NORMAL,
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = archiveBoxDataExchangeService.importArchiveBoxes(aliases, preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errorRows()).isEqualTo(2);
            assertThat(result.errors()).allSatisfy(error -> assertThat(error.value()).isEmpty());
            assertThat(count("select count(*) from app.mr_archive")).isZero();
            assertThat(count("select count(*) from app.mr_archive_box_record")).isZero();
        }

        var valid = archiveBoxDataExchangeService.importArchiveBoxes(csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                10000001,20000001,1,1,NORMAL,
                """), false);
        assertThat(valid.canImport()).isTrue();
        assertThat(valid.insertedRows()).isEqualTo(1);
        assertThat(count("select count(*) from app.mr_archive_box_record where archive_id is not null"))
                .isEqualTo(1);
    }

    @Test
    void boxFieldBoundaryConflictRejectsEntireFileBeforeMasterCreation() throws Exception {
        var file = csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                10000002,20000002,OK,C,NORMAL,
                10000001,20000001,A\001B,C,NORMAL,
                10000001,20000001,A,B\001C,NORMAL,
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = archiveBoxDataExchangeService.importArchiveBoxes(file, preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.duplicateRows()).isZero();
            assertThat(result.errors()).singleElement().satisfies(error -> {
                assertThat(error.rowNumber()).isEqualTo(4);
                assertThat(error.value()).isEmpty();
                assertThat(error.field()).isEqualTo("sjh");
            });
            assertThat(count("select count(*) from app.mr_archive_box_record")).isZero();
            assertThat(count("select count(*) from app.mr_archive")).isZero();
        }
    }

    @Test
    void scanPathComponentsRemainDistinctAndReimportIsIdempotent() throws Exception {
        var file = csv("""
                sjh,bah,brxh,folder,filename,btype,filesize
                20000001,10000001,1,A\001B,C.jpg,1,100
                20000001,10000001,1,A,B\001C.jpg,1,100
                20000001,10000001,1,A\001B,C.jpg,1,100
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = scanDataExchangeService.importScans(file, preview);
            assertThat(result.canImport()).isTrue();
            assertThat(result.duplicateRows()).isOne();
            assertThat(result.validRows()).isEqualTo(2);
            assertThat(count("select count(*) from app.mr_scan")).isEqualTo(preview ? 0 : 2);
        }
        assertThat(count("select count(*) from app.mr_scan where folder='A' and filename='B'||chr(1)||'C.jpg'")).isOne();
        var again = scanDataExchangeService.importScans(file, false);
        assertThat(again.duplicateRows()).isEqualTo(3);
        assertThat(again.insertedRows() + again.updatedRows()).isZero();
    }

    @Test
    void patientRegistrationUsesFieldBoundariesAndNotSourceRow() throws Exception {
        var file = csv("""
                bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh
                0123,Test,,,,A\001B,C,1,
                0123,Test,,,,A,B\001C,1,
                0123,Test,,,,A,B\001C,1,
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = patients.importPatients(file, preview);
            assertThat(result.canImport()).isTrue();
            assertThat(result.duplicateRows()).isOne();
            assertThat(result.validRows()).isEqualTo(2);
            assertThat(count("select count(*) from app.mr_patient")).isEqualTo(preview ? 0 : 2);
        }
        assertThat(count("select count(*) from app.mr_patient where department='A' and bingqu='B'||chr(1)||'C'")).isOne();
        var again = patients.importPatients(file, false);
        assertThat(again.duplicateRows()).isEqualTo(3);
        assertThat(again.insertedRows()).isZero();
    }

    @Test
    void duplicateBoxRetainsFirstSourceRowForUnresolvedMaster() throws Exception {
        var file = csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                123,,A,B,NORMAL,
                123,,A,B,正常,
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = archiveBoxDataExchangeService.importArchiveBoxes(file, preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.duplicateRows()).isOne();
            assertThat(result.errors()).singleElement().satisfies(error ->
                    assertThat(error.rowNumber()).isEqualTo(2));
        }
        assertThat(count("select count(*) from app.mr_archive_box_record")).isZero();
    }

    @Test
    void conflictingScanAtSamePathRejectsOtherValidRows() throws Exception {
        var file = csv("""
                sjh,bah,brxh,folder,filename,btype,filesize
                20000002,10000002,2,SYN,ok.jpg,1,10
                20000001,10000001,1,SYN,page.jpg,1,10
                20000001,10000001,1,SYN,page.jpg,2,10
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = scanDataExchangeService.importScans(file, preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).singleElement().satisfies(error -> {
                assertThat(error.field()).isEqualTo("folder/filename");
                assertThat(error.rowNumber()).isEqualTo(4);
                assertThat(error.value()).isEmpty();
            });
            assertThat(count("select count(*) from app.mr_scan")).isZero();
            assertThat(count("select count(*) from app.mr_archive")).isZero();
        }
    }

    @Test
    void boxImportRollsBackMasterAndEarlierUpdateWhenInsertFails() throws Exception {
        var file = csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                10000001,20000001,NEW,,NORMAL,
                10000002,20000002,FAIL,,NORMAL,
                """);
        var initial = csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                10000001,20000001,OLD,,NORMAL,
                """);
        assertThat(archiveBoxDataExchangeService.importArchiveBoxes(initial, false).insertedRows()).isOne();
        jdbcTemplate.execute("alter table app.mr_archive_box_record add constraint synthetic_box_guard check (box_no <> 'FAIL')");
        var plan = archiveBoxDataExchangeService.importArchiveBoxes(file, true);
        assertThat(plan.insertedRows()).isOne();
        assertThat(plan.updatedRows()).isOne();
        assertThat(count("select count(*) from app.mr_archive")).isOne();
        assertThat(count("select count(*) from app.mr_archive_box_record where box_no='OLD'")).isOne();

        // 在测试外层事务中保留原始行，嵌套事务回到导入前的保存点。
        var nested = new TransactionTemplate(transactionManager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        assertThatThrownBy(() -> nested.executeWithoutResult(status -> {
            try {
                archiveBoxDataExchangeService.importArchiveBoxes(file, false);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        })).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("synthetic_box_guard");
        assertThat(count("select count(*) from app.mr_archive")).isOne();
        assertThat(count("select count(*) from app.mr_archive_box_record where box_no='OLD'")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsRowsResolvingToSameArchiveId(boolean preview) throws Exception {
        jdbcTemplate.update("insert into app.mr_archive(bah,sjh) values ('SYN-A','SHELF-A')");
        var result = archiveBoxDataExchangeService.importArchiveBoxes(csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                SYN-A,,A,,NORMAL,
                10000003,20000003,OK,,NORMAL,
                ,SHELF-A,B,,NORMAL,
                """), preview);
        assertThat(result.canImport()).isFalse();
        assertThat(result.errors()).extracting("rowNumber").containsExactly(2, 4);
        assertThat(result.errors()).allSatisfy(error -> assertThat(error.value()).isEmpty());
        assertThat(count("select count(*) from app.mr_archive_box_record")).isZero();
        assertThat(count("select count(*) from app.mr_archive")).isOne();
    }

    @Test
    void changedBahOrOverlongBoxNumberCannotModifyExistingRow() throws Exception {
        String header = "bah,sjh,box_no,expected_box_no,status,remark\n";
        var first = archiveBoxDataExchangeService.importArchiveBoxes(
                csv(header + "10000001,20000001,A,B,NORMAL,\n"), false);
        assertThat(first.insertedRows()).isOne();
        for (boolean preview : new boolean[]{true, false}) {
            for (String badRow : new String[]{"10000002,20000001,C,B,NORMAL,",
                    "10000004,20000004," + "Z".repeat(65) + ",B,NORMAL,"}) {
                var result = archiveBoxDataExchangeService.importArchiveBoxes(
                        csv(header + "10000003,20000003,OK,,NORMAL,\n" + badRow), preview);
                assertThat(result.canImport()).isFalse();
                assertThat(result.errors()).extracting("rowNumber").containsExactly(3);
                assertThat(count("select count(*) from app.mr_archive_box_record where bah='10000001' and box_no='A'")).isOne();
                assertThat(count("select count(*) from app.mr_archive")).isOne();
            }
        }
    }

    private MockMultipartFile csv(String content) {
        return new MockMultipartFile("file", "synthetic.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    private MockMultipartFile statisticsCsv(String fileName, String bah, String sjh) {
        String content = """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                %s,C01,U01,2026-01-02,住院病案,12,%s,测试患者,测试科室,P001,2026-01-05
                """.formatted(bah, sjh);
        return new MockMultipartFile(
                "file",
                fileName,
                "text/csv",
                content.stripIndent().getBytes(StandardCharsets.UTF_8)
        );
    }

    private long count(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }
}
