package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.mapper.StatisticsMapper;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.service.ArchiveBoxDataExchangeService;
import com.weepwood.imgapi.service.DataExchangeExportService;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.StatisticsDataExchangeService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@Import({
        TabularImportFileReader.class,
        StatisticsDataExchangeService.class,
        ArchiveBoxDataExchangeService.class,
        ScanDataExchangeService.class,
        DataExchangeExportService.class
})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@DisplayName("核心数据交换 PostgreSQL 16 + Flyway 集成测试")
class CoreDataExchangePostgresqlIT extends PostgresqlIntegrationTestSupport {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.weepwood.imgapi.security.MedicalAccess importAccess;


    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StatisticsDataExchangeService statisticsDataExchangeService;

    @Autowired
    private ArchiveBoxDataExchangeService archiveBoxDataExchangeService;

    @Autowired
    private ScanDataExchangeService scanDataExchangeService;

    @Autowired
    private DataExchangeExportService exportService;

    /**
     * 核心数据交换用例只关注写入语义，不需要查询缓存；
     * 用 mock 代替真实 CacheManager，避免连带引入缓存切面。
     */
    @MockitoBean
    private org.springframework.cache.CacheManager cacheManager;

    @Autowired
    private SearchMapper patients;

    @Autowired
    private StatisticsMapper statistics;

    @Autowired
    private ArchiveBoxRecordMapper boxes;

    @BeforeEach
    void resetTables() {
        jdbcTemplate.execute("""
                truncate table app.mr_archive_box_record, app.mr_scan,
                               app.mr_statistics, app.mr_archive
                restart identity cascade
                """);
    }

    @Test
    @DisplayName("统计文件先预校验再写入，并在重复执行时更新或跳过")
    void importsStatisticsIdempotently() throws Exception {
        MockMultipartFile file = csv("statistics.csv", """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                100,C01,U01,2026-01-02,住院病案,12,100,张三,内科,P001,2026-01-05
                2,C02,U02,2026-02-03,,8,,李四,外科,P002,2026-02-07
                """);

        DataExchangeImportResult validation = statisticsDataExchangeService.importStatistics(file, true);
        DataExchangeImportResult imported = statisticsDataExchangeService.importStatistics(file, false);
        String tuple = "select ctid::text from app.mr_statistics where sjh='100'";
        String before = jdbcTemplate.queryForObject(tuple, String.class);
        DataExchangeImportResult repeated = statisticsDataExchangeService.importStatistics(file, false);
        assertThat(jdbcTemplate.queryForObject(tuple, String.class)).isEqualTo(before);

        assertThat(validation.dataset()).isEqualTo("MR_STATISTICS");
        assertThat(validation.fileName()).isEqualTo("statistics.csv");
        assertThat(validation.dryRun()).isTrue();
        assertThat(imported.dryRun()).isFalse();
        assertThat(imported.totalRows()).isEqualTo(2);
        assertThat(imported.validRows()).isEqualTo(2);
        assertThat(imported.errors()).isEmpty();
        assertThat(validation.canImport()).isTrue();
        assertThat(validation.insertedRows()).isEqualTo(2);
        assertThat(imported.insertedRows()).isEqualTo(2);
        assertThat(repeated.insertedRows()).isZero();
        assertThat(imported.matchedRows()).isZero();
        assertThat(imported.changedRows()).isZero();
        assertThat(repeated.updatedRows()).isEqualTo(1);
        assertThat(repeated.matchedRows()).isOne();
        assertThat(repeated.changedRows()).isZero();
        assertThat(repeated.duplicateRows()).isEqualTo(1);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        var entry = new com.weepwood.imgapi.entity.Log();
        entry.setMethod("POST");
        entry.setEndpointTemplate("/api/v1/data-exchange/statistics/import");
        com.weepwood.imgapi.audit.UserOperation.captureImport(request, repeated);
        com.weepwood.imgapi.audit.UserOperation.annotate(request, entry);
        assertThat(entry.getAuditAction()).isEqualTo("STATISTICS_IMPORT");
        assertThat(entry.getAuditDescription()).isEqualTo("正式导入 新增 0 匹配 1 变化 0 重复 1");
        assertThat(count("select count(*) from app.mr_statistics")).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_statistics where archive_id is not null")).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_archive")).isEqualTo(2);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "true,  2026-01-03", "false, 2026-01-03",
            "true,  2026/01/03", "false, 2026/01/03",
            "true,  2026.01.03", "false, 2026.01.03",
            "true,  2026-1-3",   "false, 2026-1-3",
            "true,  2026-02-30", "false, 2026-02-30",
            "true,  2024.2.29T23:59:59.125-05:00", "false, 2024.2.29T23:59:59.125-05:00"
    })
    void replaysExportedLegacyDatesWithoutWritingEitherTable(boolean hasShelf, String raw) throws Exception {
        jdbcTemplate.update("""
                insert into app.mr_statistics(bah,sjh,date,dischargedate,type,pages)
                values (?,?,?,?,'未扫描',1)
                """, hasShelf ? "17100004" : "760123", hasShelf ? "760123" : null, raw, raw);
        var original = registrationSnapshot();
        var writer = new StringWriter();
        exportService.exportStatistics(null,null,null,null,null,null,writer);
        assertThat(writer.toString()).contains(raw);
        var file = csv("export.csv", writer.toString());
        for (boolean preview : new boolean[]{true, false, false}) {
            var result = statisticsDataExchangeService.importStatistics(file, preview);
            assertThat(registrationSnapshot()).isEqualTo(original);
            assertThat(result.insertedRows()).isZero();
            if ("2026-02-30".equals(raw)) {
                assertThat(result.canImport()).isFalse();
                assertThat(result.errors()).extracting("field").containsExactly("date", "dischargedate");
                continue;
            }
            assertThat(result.errors()).isEmpty();
            assertThat(result.canImport()).isTrue();
            assertThat(result.matchedRows()).isEqualTo(hasShelf ? 1 : 0);
            assertThat(result.duplicateRows()).isEqualTo(hasShelf ? 0 : 1);
            assertThat(result.changedRows()).isZero();
            if (!preview) {
                assertThat(statisticsAudit(result)).isEqualTo(hasShelf
                        ? "正式导入 新增 0 匹配 1 变化 0 重复 0" : "正式导入 新增 0 匹配 0 变化 0 重复 1");
            }
        }
    }

    private java.util.List<?> registrationSnapshot() {
        // xmin alone cannot distinguish updates made in the same test transaction.
        return java.util.List.of(
                jdbcTemplate.queryForList("select ctid::text, * from app.mr_statistics order by id"),
                jdbcTemplate.queryForList("select ctid::text, * from app.mr_archive order by id"));
    }

    private String statisticsAudit(DataExchangeImportResult result) {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        var entry = new com.weepwood.imgapi.entity.Log();
        entry.setMethod("POST");
        entry.setEndpointTemplate("/api/v1/data-exchange/statistics/import");
        com.weepwood.imgapi.audit.UserOperation.captureImport(request, result);
        com.weepwood.imgapi.audit.UserOperation.annotate(request, entry);
        assertThat(entry.getAuditAction()).isEqualTo("STATISTICS_IMPORT");
        return entry.getAuditDescription();
    }

    @Test
    void mixedReplayOnlyChangesTheIntendedFieldsOnce() throws Exception {
        jdbcTemplate.update("""
                insert into app.mr_statistics(bah,sjh,date,dischargedate,type,pages) values
                ('18701001','870101','2026.1.3','2026/01/02','未扫描',1),
                ('18701002','870102','2026-1-3','2026.1.2','未扫描',2)
                """);
        var before = registrationSnapshot();
        var writer = new StringWriter();
        exportService.exportStatistics(null,null,null,null,null,null,writer);
        var edited = writer.toString().replace(",2,870102", ",3,870102");
        assertThat(edited).contains(",3,870102");
        var conflict = csv("conflict.csv", edited.replace("18701001", "18701003"));
        for (boolean preview : new boolean[]{true, false}) {
            assertThat(statisticsDataExchangeService.importStatistics(conflict, preview).canImport()).isFalse();
            assertThat(registrationSnapshot()).isEqualTo(before);
        }
        var update = csv("update.csv", edited);
        var dry = statisticsDataExchangeService.importStatistics(update, true);
        assertThat(dry.matchedRows()).isEqualTo(2);
        assertThat(dry.changedRows()).isOne();
        assertThat(registrationSnapshot()).isEqualTo(before);
        var result = statisticsDataExchangeService.importStatistics(update, false);
        assertThat(statisticsAudit(result)).isEqualTo("正式导入 新增 0 匹配 2 变化 1 重复 0");
        assertThat(jdbcTemplate.queryForList("select date, dischargedate, pages from app.mr_statistics order by id"))
                .extracting(row -> row.get("date"), row -> row.get("dischargedate"), row -> row.get("pages"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("2026.1.3","2026/01/02",1),
                        org.assertj.core.groups.Tuple.tuple("2026-1-3","2026.1.2",3));
        assertThat(count("select count(*) from mr_archive where sjh='870102' and page_count=3 and discharge_date is null")).isOne();
        var after = registrationSnapshot();
        assertThat(statisticsDataExchangeService.importStatistics(update, false).changedRows()).isZero();
        assertThat(registrationSnapshot()).isEqualTo(after);
    }

    @Test
    void noShelfAnchorRejectsBrokenTimeInsteadOfGuessingAnIdentityConflict() throws Exception {
        jdbcTemplate.update("""
                insert into app.mr_statistics(bah,date,dischargedate,type,pages)
                values ('871202','2024/2/29 09:60','2024.2.28','未扫描',1)
                """);
        var before = registrationSnapshot();
        var file = csv("anchor.csv", """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                871202,,,2024-02-29,未扫描,1,,,,,2024-02-28
                """);
        for (boolean preview : new boolean[]{true, false}) {
            var result = statisticsDataExchangeService.importStatistics(file, preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("field").containsExactly("date/dischargedate");
            assertThat(registrationSnapshot()).isEqualTo(before);
        }
    }

    @Test
    void realDateCorrectionPreservesTheOtherDayAndRejectsDamagedSource() throws Exception {
        jdbcTemplate.update("""
                insert into app.mr_statistics(bah,sjh,date,dischargedate,type,pages)
                values ('871201','871201','2024.2.29','2024/2/28','未扫描',1)
                """);
        var file = csv("correction.csv", """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                871201,,,2024-03-01,未扫描,1,871201,,,,2024-02-28
                """);
        assertThat(statisticsDataExchangeService.importStatistics(file, false).changedRows()).isOne();
        assertThat(count("select count(*) from mr_statistics where date='2024-03-01' and dischargedate='2024/2/28'")).isOne();
        assertThat(count("select count(*) from mr_archive where archive_date=date '2024-03-01'")).isOne();
        assertThat(statisticsDataExchangeService.importStatistics(file, false).changedRows()).isZero();
        jdbcTemplate.update("update app.mr_statistics set dischargedate='2024-02-28 25:00'");
        var before = registrationSnapshot();
        for (boolean preview : new boolean[]{true, false}) {
            var rejected = statisticsDataExchangeService.importStatistics(file, preview);
            assertThat(rejected.canImport()).isFalse();
            assertThat(rejected.errors()).extracting("field").containsExactly("date/dischargedate");
            assertThat(registrationSnapshot()).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("相同上架号导入新内容时更新原统计记录")
    void updatesStatisticsBySjh() throws Exception {
        statisticsDataExchangeService.importStatistics(csv("initial.csv", """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                100,C01,U01,2026-01-02,住院病案,12,100,张三,内科,P001,2026-01-05
                """), false);

        DataExchangeImportResult result = statisticsDataExchangeService.importStatistics(csv("update.csv", """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                100,C01,U02,2026-01-02,住院病案,20,100,张三,内科,P001,2026-01-05
                """), false);

        assertThat(result.updatedRows()).isEqualTo(1);
        assertThat(result.matchedRows()).isOne();
        assertThat(result.changedRows()).isOne();
        assertThat(result.insertedRows()).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "select pages from app.mr_statistics where sjh = '100'",
                Integer.class
        )).isEqualTo(20);
    }

    @Test
    @DisplayName("装箱数据解析 archive_id 后可重复更新而不产生重复记录")
    void importsArchiveBoxesByStableArchiveId() throws Exception {
        statisticsDataExchangeService.importStatistics(csv("statistics.csv", """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                100,C01,U01,2026-01-02,住院病案,12,100,张三,内科,P001,2026-01-05
                2,C02,U02,2026-02-03,住院病案,8,,李四,外科,P002,2026-02-07
                """), false);

        MockMultipartFile boxFile = csv("boxes.csv", """
                bah,sjh,box_no,expected_box_no,status,remark
                100,100,A-01,A-01,NORMAL,
                2,,A-02,A-02,MISSING,待补档
                """);

        DataExchangeImportResult validation = archiveBoxDataExchangeService.importArchiveBoxes(boxFile, true);
        DataExchangeImportResult imported = archiveBoxDataExchangeService.importArchiveBoxes(boxFile, false);
        DataExchangeImportResult repeated = archiveBoxDataExchangeService.importArchiveBoxes(boxFile, false);

        assertThat(validation.dataset()).isEqualTo("MR_ARCHIVE_BOX_RECORD");
        assertThat(validation.fileName()).isEqualTo("boxes.csv");
        assertThat(validation.dryRun()).isTrue();
        assertThat(imported.dryRun()).isFalse();
        assertThat(imported.totalRows()).isEqualTo(2);
        assertThat(imported.validRows()).isEqualTo(2);
        assertThat(imported.errors()).isEmpty();
        assertThat(validation.canImport()).isTrue();
        assertThat(validation.insertedRows()).isEqualTo(2);
        assertThat(imported.insertedRows()).isEqualTo(2);
        assertThat(repeated.updatedRows()).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_archive_box_record")).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_archive_box_record where archive_id is not null")).isEqualTo(2);
    }

    @Test
    @DisplayName("无法唯一关联的装箱记录在预校验阶段拒绝")
    void rejectsUnresolvableArchiveBox() throws Exception {
        DataExchangeImportResult result = archiveBoxDataExchangeService.importArchiveBoxes(csv("boxes.csv", """
                bah,sjh,box_no,expected_box_no,status,remark
                1234567,,A-01,A-01,NORMAL,无法关联
                """), true);

        assertThat(result.canImport()).isFalse();
        assertThat(result.errorRows()).isEqualTo(1);
        assertThat(result.totalRows()).isEqualTo(1);
        assertThat(result.validRows()).isEqualTo(1);
        assertThat(result.insertedRows()).isZero();
        assertThat(result.updatedRows()).isZero();
        assertThat(result.errors().getFirst().message()).contains("无法唯一关联");
        assertThat(count("select count(*) from app.mr_archive_box_record")).isZero();
    }

    @Test
    @DisplayName("扫描记录支持预校验、幂等导入、受控更新和可重新导入导出")
    void importsScansIdempotently() throws Exception {
        String indexDefinition = jdbcTemplate.queryForObject("""
                select indexdef
                from pg_indexes
                where schemaname = 'app'
                  and tablename = 'mr_scan'
                  and indexname = 'idx_mr_scan_folder_filename'
                """, String.class);
        assertThat(indexDefinition)
                .isNotBlank()
                .contains("USING btree (folder, filename)");

        statisticsDataExchangeService.importStatistics(csv("statistics.csv", """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                100,C01,U01,2026-01-02,住院病案,12,100,张三,内科,P001,2026-01-05
                """), false);

        MockMultipartFile file = csv("scans.csv", """
                sjh,bah,brxh,folder,filename,btype,filesize
                100,100,BR001,24.04/24.04.07/100-1,0001.jpg,3,1234
                200,200,BR002,24.04/24.04.07/200-2,0001.jpg,4,2345
                """);

        DataExchangeImportResult validation = scanDataExchangeService.importScans(file, true);
        DataExchangeImportResult imported = scanDataExchangeService.importScans(file, false);
        DataExchangeImportResult repeated = scanDataExchangeService.importScans(file, false);

        assertThat(validation.dataset()).isEqualTo("MR_SCAN");
        assertThat(validation.fileName()).isEqualTo("scans.csv");
        assertThat(validation.dryRun()).isTrue();
        assertThat(imported.dryRun()).isFalse();
        assertThat(imported.totalRows()).isEqualTo(2);
        assertThat(imported.validRows()).isEqualTo(2);
        assertThat(imported.errors()).isEmpty();
        assertThat(validation.canImport()).isTrue();
        assertThat(validation.insertedRows()).isEqualTo(2);
        assertThat(imported.insertedRows()).isEqualTo(2);
        assertThat(repeated.insertedRows()).isZero();
        assertThat(repeated.updatedRows()).isZero();
        assertThat(repeated.duplicateRows()).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_scan")).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_scan where archive_id is not null")).isEqualTo(2);
        assertThat(count("select count(*) from app.mr_archive")).isEqualTo(2);

        DataExchangeImportResult updated = scanDataExchangeService.importScans(csv("scan-update.csv", """
                sjh,bah,brxh,folder,filename,btype,filesize
                100,100,BR001,24.04/24.04.07/100-1,0001.jpg,3,3456
                """), false);

        assertThat(updated.updatedRows()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select btype from app.mr_scan where sjh = '100'",
                Integer.class
        )).isEqualTo(3);

        StringWriter scanWriter = new StringWriter();
        exportService.exportScan(null, "100", null, null, null, null, null, scanWriter);
        assertThat(scanWriter.toString()).startsWith(
                "\uFEFFsjh,bah,brxh,folder,filename,btype,filesize\n"
        );
        assertThat(scanWriter.toString()).contains("100,100,BR001,24.04/24.04.07/100-1,0001.jpg,3,3456");
    }

    @Test
    @DisplayName("GB18030 文件可识别，导出 CSV 保持英文可导入表头")
    void supportsGb18030AndReimportableExports() throws Exception {
        String content = """
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                100,C01,U01,2026-01-02,住院病案,12,100,张三,内科,P001,2026-01-05
                """;
        MockMultipartFile gbFile = new MockMultipartFile(
                "file",
                "statistics.csv",
                "text/csv",
                content.getBytes(Charset.forName("GB18030"))
        );
        DataExchangeImportResult result = statisticsDataExchangeService.importStatistics(gbFile, false);

        StringWriter statisticsWriter = new StringWriter();
        exportService.exportStatistics(null, null, null, null, null, null, statisticsWriter);

        assertThat(result.encoding()).isEqualTo("GB18030");
        assertThat(statisticsWriter.toString()).startsWith(
                "\uFEFFbah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate\n"
        );
        assertThat(statisticsWriter.toString()).contains("张三,内科,P001");
    }

    private MockMultipartFile csv(String fileName, String content) {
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

    @Test
    @DisplayName("扫描 CSV 原表头不变，非连续 ID 精确达限、探测下一行和末卷")
    void scanCsvContinuationUsesLastExportedId() throws Exception {
        // Private transaction-local fixture: avoid production triggers and exercise the full 100k boundary.
        jdbcTemplate.execute("""
                create temporary table mr_scan (
                  id integer primary key, sjh text, bah text, brxh text, folder text,
                  filename text, btype integer, file_size bigint, uploadflag integer default 1
                ) on commit drop
                """);
        jdbcTemplate.execute("""
                insert into pg_temp.mr_scan
                select n * 3, '100', '1', 'synthetic', 'fixture', n || '.jpg', 3, 45
                from generate_series(1, 100000) n
                """);
        jdbcTemplate.execute("insert into pg_temp.mr_scan values (300001,'100','1','synthetic','fixture','skip.jpg',4,45)");
        var exact = scanVolume(null);
        assertThat(exact.getHeader("X-Export-Row-Count")).isEqualTo("100000");
        assertThat(exact.getHeader("X-Export-Has-More")).isEqualTo("false");
        assertThat(exact.getHeader("X-Export-Next-After-Id")).isNull();
        assertThat(exact.getContentAsString(StandardCharsets.UTF_8).lines().count()).isEqualTo(100001);
        jdbcTemplate.execute("insert into pg_temp.mr_scan values (400007,'100','1','synthetic','fixture','end.jpg',3,65)");
        var first = scanVolume(null);
        assertThat(first.getHeader("X-Export-Has-More")).isEqualTo("true");
        assertThat(first.getHeader("X-Export-Next-After-Id")).isEqualTo("300000");
        assertThat(first.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(java.util.Arrays.equals(first.getContentAsByteArray(), exact.getContentAsByteArray())).isTrue();
        var last = scanVolume(Long.parseLong(first.getHeader("X-Export-Next-After-Id")));
        String header = "\uFEFFsjh,bah,brxh,folder,filename,btype,filesize\n";
        assertThat(last.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(header + "100,1,synthetic,fixture,end.jpg,3,65\n");
        assertThat(last.getHeader("X-Export-Has-More")).isEqualTo("false");
        assertThat(last.getHeader("X-Export-Row-Count")).isEqualTo("1");
        assertThat(last.getHeader("X-Export-Next-After-Id")).isNull();
        var empty = scanVolume(400007L);
        assertThat(empty.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(header);
        assertThat(empty.getHeader("X-Export-Has-More")).isEqualTo("false");
        assertThat(empty.getHeader("X-Export-Row-Count")).isEqualTo("0");
        assertThat(empty.getHeader("X-Export-Next-After-Id")).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"mr_patient", "mr_archive", "mr_statistics", "mr_archive_box_record"})
    void everyCsvReportsExactBoundaryAndAdvancesAcrossGaps(String table) throws Exception {
        // Copy the column types only, not constraints/triggers on hospital data.
        jdbcTemplate.execute("create temporary table " + table
                + " on commit drop as select * from app." + table + " with no data");
        jdbcTemplate.execute("insert into pg_temp." + table
                + "(id,bah) select n*3, '5' from generate_series(1,99999) n");
        var first = otherVolume(table, null);
        assertThat(first.getHeader("X-Export-Row-Count")).isEqualTo("99999");
        assertThat(first.getHeader("X-Export-Has-More")).isEqualTo("false");
        jdbcTemplate.execute("insert into pg_temp." + table + "(id,bah) values (300000,'5'),(300001,'7')");
        var exact = otherVolume(table, null);
        assertThat(exact.getHeader("X-Export-Row-Count")).isEqualTo("100000");
        assertThat(exact.getHeader("X-Export-Has-More")).isEqualTo("false");
        assertThat(exact.getHeader("X-Export-Next-After-Id")).isNull();
        jdbcTemplate.execute("insert into pg_temp." + table + "(id,bah) values (400007,'5')");
        var full = otherVolume(table, null);
        assertThat(full.getHeader("X-Export-Next-After-Id")).isEqualTo("300000");
        assertThat(full.getHeader("X-Export-Has-More")).isEqualTo("true");
        assertThat(java.util.Arrays.equals(full.getContentAsByteArray(), exact.getContentAsByteArray())).isTrue();
        var last = otherVolume(table, 300000L);
        assertThat(last.getHeader("X-Export-Row-Count")).isEqualTo("1");
        assertThat(last.getHeader("X-Export-Has-More")).isEqualTo("false");
        assertThat(last.getContentAsString(StandardCharsets.UTF_8).lines().count()).isEqualTo(2);
    }

    private org.springframework.mock.web.MockHttpServletResponse otherVolume(String table, Long cursor) throws Exception {
        var controller = new com.weepwood.imgapi.controller.DataExchangeController(null, null, null, null, exportService);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        switch (table) {
            case "mr_patient" -> controller.exportPatients("5", cursor, response);
            case "mr_statistics" -> controller.exportStatistics(null,"5",null,null,null,null,cursor,response);
            case "mr_archive" -> controller.exportArchives(null,"5",null,null,null,null,null,cursor,response);
            case "mr_archive_box_record" -> controller.exportArchiveBoxes(null,"5",null,null,null,cursor,response);
            default -> throw new AssertionError(table);
        }
        return response;
    }

    private org.springframework.mock.web.MockHttpServletResponse scanVolume(Long after) throws Exception {
        var controller = new com.weepwood.imgapi.controller.DataExchangeController(null, null, null, null, exportService);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        response.setBufferSize(16);
        controller.exportScan(null, null, null, "fixture", null, 3, after, response);
        return response;
    }

    @Test
    @DisplayName("扫描 CSV 拒绝非法游标；输出异常向上传递")
    void scanExportFailureCannotMasqueradeAsSuccess() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> scanVolume(-1L))
                .isInstanceOf(IllegalArgumentException.class);
        var failed = new java.io.Writer() {
            @Override public void write(char[] b, int off, int len) throws java.io.IOException {
                throw new java.io.IOException("synthetic interrupted response");
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                exportService.exportScan(null, null, null, null, null, null, null, failed))
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("interrupted");
    }

    @Test
    void patientListCountAndCsvMatchLiteralSubstring() throws Exception {
        jdbcTemplate.update("insert into app.mr_patient(bah,name) values ('870001',?), ('870002','DemoX')", "Demo_%\\");
        for (String keyword : new String[]{"demo", "_", "%", "\\"}) {
            int expected = keyword.equals("demo") ? 2 : 1;
            assertThat(patients.findAllPaginated(0, 10, keyword)).hasSize(expected);
            assertThat(patients.countAll(keyword)).isEqualTo(expected);
            StringWriter csv = new StringWriter();
            exportService.exportPatients(keyword, csv);
            assertThat(csv.toString().lines()).hasSize(expected + 1);
            assertThat(csv.toString()).contains("870001");
        }
    }

    @Test
    void statisticsListCountAndCsvMatchCalendarDayAndLiteralCodes() throws Exception {
        jdbcTemplate.update("""
                insert into app.mr_statistics(bah,sjh,date,pages) values
                ('Demo_1','Shelf%1','2026/2/3',1), ('DemoX1','Shelf21','2026.02.03',2),
                ('Demo_2','Shelf%2','2026/2/30',3)
                """);
        String day = "2026-02-03";
        assertThat(statistics.findWithConditionAndPagination(0, 10, null, "demo_", "shelf%", null,
                day, day, "date", "asc")).extracting("bah").containsExactly("Demo_1");
        assertThat(statistics.getTotalCountByCondition(null, "demo_", "shelf%", null, day, day)).isOne();
        StringWriter csv = new StringWriter();
        assertThat(statistics.getExportCount(null, "demo_", "shelf%", null, day, day, 100001)).isOne();
        assertThat(statistics.findByDate("2026.02.03")).hasSize(2);
        assertThat(statistics.findByDate("%")).isEmpty();
        assertThat(statistics.getDateStatisticsByCondition(day, day, null)).extracting("date").containsExactly(day);
        exportService.exportStatistics(null, "demo_", "shelf%", null, day, day, csv);
        assertThat(csv.toString().lines()).hasSize(2);
        assertThat(csv.toString()).contains("Demo_1");
    }

    @Test
    void numericStatisticsCsvMatchesSearchTermsWithoutChangingSource() throws Exception {
        jdbcTemplate.update("insert into app.mr_statistics(bah,sjh,date,pages) values ('12345','98765','2026/1/1',1)");
        StringWriter csv = new StringWriter();
        exportService.exportStatistics(null, " 0012345 ", "098765", null, null, null, csv);
        assertThat(csv.toString()).contains("12345", "98765").doesNotContain("0012345", "098765");
    }

    @Test
    void linkedBoxMatchesOnceWithoutWritingSuggestedCodeIntoCsv() throws Exception {
        jdbcTemplate.update("""
                insert into app.mr_statistics(bah,sjh,date,pages) values
                ('876543','712345','2026-02-03',1), ('876543','712345','2026-02-04',2)
                """);
        jdbcTemplate.update("""
                insert into app.mr_archive_box_record(bah,sjh,box_no) values
                (null,'712345','Box_1'), ('876543','712346','BoxX1')
                """);
        for (String keyword : new String[]{null, "876543"}) {
            String bah = keyword == null ? "00876543" : null;
            String key = keyword == null ? "876543" : null;
            assertThat(boxes.findPage(0, 10, keyword, bah, key, "00712345", "712345", "box_", null, null, null))
                    .extracting("sjh").containsExactly("712345");
            assertThat(boxes.countPage(keyword, bah, key, "00712345", "712345", "box_", null)).isOne();
            StringWriter csv = new StringWriter();
            exportService.exportArchiveBoxes(keyword, bah, "00712345", "box_", null, csv);
            assertThat(csv.toString().lines()).hasSize(2);
            assertThat(csv.toString()).contains("712345").doesNotContain("876543");
        }
        assertThat(boxes.countPage(null, null, null, null, null, "box_", null)).isOne();
        StringWriter normal = new StringWriter();
        exportService.exportArchiveBoxes(null, null, null, "box_", " 正常 ", normal);
        assertThat(normal.toString()).contains("712345").doesNotContain("712346");
        assertThat(boxes.countBoxGroups("box_")).isOne();
        assertThat(boxes.findBoxGroups(0, 10, "box_")).extracting("boxNo").containsExactly("Box_1");
    }

    @Test
    void longPaddedSearchAndCsvRetainNumericMatchingAndDoNotInventBah() throws Exception {
        jdbcTemplate.update("""
                insert into app.mr_archive_box_record(bah,sjh,box_no) values
                ('219999','7000001','direct'),('X00219999','7000002','literal'),
                ('X219999','7000003','unrelated'),(null,'7000004','suggestion'),
                ('00219999','7000005','both')
                """);
        jdbcTemplate.update("""
                insert into app.mr_statistics(bah,sjh,date,pages) values
                ('219999','7000004','2026-01-01',2),('00219999','7000005','2026-01-02',1)
                """);
        var result = boxes.findPage(0,25,null,"00219999","219999",null,null,null,null,"updatedAt","desc");
        assertThat(result).extracting(r -> r.getBoxNo()).containsExactlyInAnyOrder("direct","literal","suggestion","both");
        assertThat(boxes.countPage(null,"00219999","219999",null,null,null,null)).isEqualTo(4);
        assertThat(boxes.countPage(null,null,null,"07000001","7000001",null,null)).isOne();
        var out = new StringWriter();
        exportService.exportArchiveBoxes(null,"00219999",null,null,null,out);
        assertThat(out.toString()).contains("direct","literal",",7000004,suggestion","both").doesNotContain("unrelated","219999,7000004");
        assertThat(out.toString().lines().count()).isEqualTo(5);
    }

    @Test
    void deepBoxPageKeepsSortTiesFiltersAndEditVersions() {
        jdbcTemplate.execute("""
                insert into app.mr_archive_box_record(bah,sjh,box_no,updated_at)
                select '10001001',(7000000+i)::text,'SYNTH',timestamp '2026-01-01'
                from generate_series(1,1010) i
                """);
        var reference = boxes.findPage(0,1010,null,null,null,null,null,"SYNTH","NORMAL","updatedAt","desc");
        var page = boxes.findPage(1000,10,null,null,null,null,null,"SYNTH","NORMAL","updatedAt","desc");
        assertThat(page).hasSize(10).containsExactlyElementsOf(reference.subList(1000,1010));
        assertThat(page).allSatisfy(row -> assertThat(row.getEditVersion()).hasSize(64));
    }

    @Test
    void exportSearchKeepsLiteralPatternsAndColumnBoundaries() throws Exception {
        jdbcTemplate.execute("""
                insert into app.mr_statistics(bah,sjh,cid,openerno,patientname) values
                ('7100001','7100001','left','right','abc%_xyz'),('7100002','7100002',null,null,'abc90xyz')
                """);
        var out = new StringWriter();
        exportService.exportStatistics("abc%_xyz",null,null,null,null,null,out);
        assertThat(out.toString()).contains("7100001").doesNotContain("7100002");
        var split = new StringWriter();
        exportService.exportStatistics("left" + (char) 1 + "right",null,null,null,null,null,split);
        assertThat(split.toString().lines().count()).isOne();
    }
}
