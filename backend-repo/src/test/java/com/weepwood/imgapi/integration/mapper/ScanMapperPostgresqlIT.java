package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@DisplayName("ScanMapper PostgreSQL 16 + Flyway 集成测试")
class ScanMapperPostgresqlIT extends PostgresqlIntegrationTestSupport {

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ScanMapper scanMapper;

    @Autowired
    private SqlSessionTemplate sqlSession;

    @Autowired
    private MigrationJobMapper migrationJobMapper;

    @Autowired
    private com.weepwood.imgapi.mapper.ImageContentMapper imageContentMapper;

    @Test
    void legacyLookupLimitsAreEnforcedInPostgresql() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan(bah,brxh,filename,folder,uploadflag,pages)
                SELECT '7654321','7654321','synthetic-' || n || '.jpg','synthetic',1,n
                FROM generate_series(1,2005) n
                """);
        assertThat(scanMapper.findByBah("7654321", "7654321", 1001)).hasSize(1001);
        assertThat(scanMapper.findByBah("7654321", "7654321", 2001)).hasSize(2001);
        assertThat(scanMapper.findByBrxh("7654321", 1001)).hasSize(1001);
        assertThat(scanMapper.findByFolder("synthetic", 1001)).hasSize(1001);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.mr_scan WHERE bah='7654321'", Long.class)).isEqualTo(2005L);
    }

    @Test
    void legacyImageLookupIsExactActiveAndBounded() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan(bah,brxh,filename,folder,uploadflag)
                VALUES ('000123','456','legacy.jpg','synthetic',1),
                       ('000123','456','legacy.jpg','synthetic',0),
                       ('123','456','legacy.jpg','synthetic',1),
                       ('000123','789','legacy.jpg','synthetic',1)
                """);
        assertThat(imageContentMapper.findActiveLegacyCandidates("000123","456","synthetic","legacy.jpg"))
                .hasSize(1).allSatisfy(scan -> assertThat(scan.getUploadFlag()).isEqualTo(1));
        assertThat(imageContentMapper.findActiveLegacyCandidates("00123","456","synthetic","legacy.jpg")).isEmpty();
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan(bah,brxh,filename,folder,uploadflag)
                VALUES ('000123','456','legacy.jpg','synthetic',1),
                       ('000123','456','legacy.jpg','synthetic',1)
                """);
        // JdbcTemplate writes bypass the MyBatis session's local cache inside @MybatisTest.
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM app.mr_scan
                WHERE bah='000123' AND brxh='456' AND folder='synthetic'
                  AND filename='legacy.jpg' AND uploadflag != 0
                """, Long.class)).isEqualTo(3L);
        sqlSession.clearCache();
        assertThat(imageContentMapper.findActiveLegacyCandidates("000123","456","synthetic","legacy.jpg")).hasSize(2);
    }

    @Test
    void activeIdLookupExcludesSoftDeletedRowsEvenWhenOssKeyExists() {
        Integer active = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan(bah,filename,folder,uploadflag,oss_url)
                VALUES ('123','url-active.jpg','synthetic',1,'synthetic-active') RETURNING id
                """, Integer.class);
        Integer deleted = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan(bah,filename,folder,uploadflag,oss_url)
                VALUES ('123','url-deleted.jpg','synthetic',0,'synthetic-deleted') RETURNING id
                """, Integer.class);
        assertThat(scanMapper.findActiveByIds(List.of(active, deleted))).extracting(Scan::getId).containsExactly(active);
        assertThat(scanMapper.findActiveByIds(List.of(deleted))).isEmpty();
    }

    @Test
    void legacyCursorMatchesOldOffsetPageIncludingPartialIdentifiersAndOtherFilters() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan(bah,sjh,filename,folder,uploadflag,pages)
                VALUES ('00123','0008','cursor-a.jpg','synthetic',1,1),
                       ('1234','800','cursor-b.jpg','synthetic',1,1),
                       ('1235','800','excluded.jpg','synthetic',1,1),
                       ('1236','800','cursor-c.jpg','synthetic',0,1)
                """);
        ScanRequest request = new ScanRequest();
        request.setBah("123"); request.setSjh("8"); request.setFilename("cursor-");
        request.setFolder("synthetic"); request.setPages(1); request.setUploadFlag(1);
        var first = scanMapper.findLegacyConditionAfterId(request, 0, 1);
        assertThat(first).extracting(Scan::getFilename).containsExactly("cursor-a.jpg");
        var next = scanMapper.findLegacyConditionAfterId(request, first.getFirst().getId(), 2);
        assertThat(next).extracting(Scan::getId).containsExactlyElementsOf(
                scanMapper.findByConditionWithPagination(request, 1, 2).stream().map(Scan::getId).toList());
        assertThat(next).extracting(Scan::getFilename).containsExactly("cursor-b.jpg");
        assertThat(scanMapper.countByCondition(request)).isEqualTo(2L);
    }

    @Test
    void actualCursorJsonContractWithRealMapperAndService() throws Exception {
        Integer first = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan(bah,sjh,filename,folder,uploadflag)
                VALUES ('00098765431','987654321','http-cursor-first.jpg','synthetic',1) RETURNING id
                """, Integer.class);
        Integer second = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan(bah,sjh,filename,folder,uploadflag)
                VALUES ('987654319','987654322','http-cursor-second.jpg','synthetic',1) RETURNING id
                """, Integer.class);
        var service = new com.weepwood.imgapi.service.impl.ScanServiceImpl(scanMapper,
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.ImageTypeService.class), org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
        // Isolated MVC contract test, not a substitute for application permission tests.
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new com.weepwood.imgapi.controller.ScanController(service,
                        org.mockito.Mockito.mock(com.weepwood.imgapi.service.ArchiveExportService.class))).build();
        String url = "/api/v1/scan/cursor/condition";
        String filters = "{\"bah\":\"00098765431\"}";
        var exact = mvc.perform(post(url)
                .param("afterId", "0").param("size", "1")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(filters));
        exact.andExpect(status().isOk())
                .andExpect(jsonPath("$.data.list[0].id").value(first))
                .andExpect(jsonPath("$.data.list[0].bah").value("00098765431"))
                .andExpect(jsonPath("$.data.hasMore").value(false))
                .andExpect(jsonPath("$.data.total").doesNotExist());
        var legacy = mvc.perform(post(url)
                .param("afterId", "0").param("size", "1").param("legacyContains", "true")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(filters));
        legacy.andExpect(status().isOk())
                .andExpect(jsonPath("$.data.list[0].id").value(first))
                .andExpect(jsonPath("$.data.nextCursorId").value(first))
                .andExpect(jsonPath("$.data.hasMore").value(true))
                .andExpect(jsonPath("$.data.size").value(1))
                .andExpect(jsonPath("$.data.total").doesNotExist());
        mvc.perform(post(url)
                .param("afterId", first.toString()).param("size", "1").param("legacyContains", "true")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(filters))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.list[0].id").value(second))
                .andExpect(jsonPath("$.data.hasMore").value(false))
                .andExpect(jsonPath("$.data.nextCursorId").doesNotExist());
    }

    @Test
    void filteredCursorUsesWholeNumericKeyAndNeverMatchesPartialIdentifier() {
        jdbcTemplate.update("INSERT INTO app.mr_scan(bah,filename,folder,uploadflag,pages) VALUES ('00123','cursor-a.jpg','synthetic',1,1),('1234','cursor-b.jpg','synthetic',1,2)");
        ScanRequest request = new ScanRequest(); request.setBah("123");
        List<Scan> rows = scanMapper.findByConditionAfterId(request, 0, 2);
        assertThat(rows).extracting(Scan::getBah).containsExactly("00123");
        assertThat(scanMapper.findByConditionAfterId(request, rows.getFirst().getId(), 2)).isEmpty();
    }

    @Test
    @DisplayName("同一精确编号的游标与 OFFSET 页一致，兼容包含查询仍保留原语义")
    void comparesEquivalentCursorAndOffsetWithoutConflatingLegacyContainsSearch() {
        LegacyArchiveRows.update(jdbcTemplate, """
                INSERT INTO app.mr_scan(bah,sjh,filename,folder,uploadflag,pages)
                VALUES ('000654321','00043210','plan-a.jpg','synthetic',1,1),
                       ('654321','43210','plan-b.jpg','synthetic',1,2),
                       ('654321','43210','plan-c.jpg','synthetic',1,3),
                       ('6543219','432109','plan-partial.jpg','synthetic',1,4)
                """);
        ScanRequest request = new ScanRequest();
        request.setBah("654321");
        List<Scan> first = scanMapper.findByConditionAfterId(request, 0, 1);
        assertThat(first).hasSize(1);
        List<Scan> cursor = scanMapper.findByConditionAfterId(request, first.getFirst().getId(), 2);
        List<Integer> offset = jdbcTemplate.queryForList("""
                SELECT id FROM app.mr_scan
                WHERE app.numeric_code_key(bah)=app.numeric_code_key(?)
                ORDER BY id LIMIT 2 OFFSET 1
                """, Integer.class, "654321");
        assertThat(cursor).extracting(Scan::getId).containsExactlyElementsOf(offset);
        assertThat(cursor).extracting(Scan::getFilename).containsExactly("plan-b.jpg", "plan-c.jpg");
        assertThat(scanMapper.countByCondition(request)).isEqualTo(4L);
        assertThat(scanMapper.findByConditionWithPagination(request, 0, 10))
                .extracting(Scan::getFilename).containsExactly("plan-a.jpg", "plan-b.jpg", "plan-c.jpg", "plan-partial.jpg");
        String explain = jdbcTemplate.queryForObject("""
                EXPLAIN (ANALYZE,BUFFERS,SETTINGS,FORMAT JSON)
                SELECT * FROM app.mr_scan
                WHERE app.numeric_code_key(bah)=app.numeric_code_key(?) AND id>?
                ORDER BY id LIMIT 2
                """, String.class, "654321", first.getFirst().getId());
        assertThat(explain).contains("Plan", "Actual Rows", "Execution Time");
    }

    @Test
    void actualPlanScriptVerifiesEquivalentNonemptyPagesForBothIdentifierKinds() throws Exception {
        LegacyArchiveRows.update(jdbcTemplate, """
                INSERT INTO app.mr_scan(bah,sjh,filename,folder,uploadflag,pages)
                VALUES ('000765432','00054321','plan-proof-a.jpg','synthetic',1,1),
                       ('7654329','543219','plan-proof-unrelated.jpg','synthetic',1,2),
                       ('765432','54321','plan-proof-b.jpg','synthetic',0,3),
                       ('765432','54321','plan-proof-c.jpg','synthetic',1,4)
                """);
        String script = java.nio.file.Files.readString(java.nio.file.Path.of("scripts/inspect-query-plans.sql"));
        String start = "-- BEGIN EXACT PAGE EVIDENCE SQL";
        String end = "-- END EXACT PAGE EVIDENCE SQL";
        assertThat(script).contains(start, end);
        String query = script.substring(script.indexOf(start) + start.length(), script.indexOf(end)).trim();
        for (String column : List.of("bah", "sjh")) {
            String code = column.equals("bah") ? "765432" : "54321";
            Map<String, Object> first = compareScriptPage(query, column, code, 0);
            assertThat(first.get("comparable")).isEqualTo(true);
            assertThat(first.get("matched_after_id")).isEqualTo(0);
            Map<String, Object> later = compareScriptPage(query, column, code, 1);
            assertThat(later.get("comparable")).isEqualTo(true);
            ScanRequest request = new ScanRequest();
            if (column.equals("bah")) request.setBah(code);
            else request.setSjh(code);
            assertThat(later.get("matched_after_id"))
                    .isEqualTo(scanMapper.findByConditionAfterId(request, 0, 1).getFirst().getId());
            assertThat(compareScriptPage(query, column, code, 3).get("comparable")).isEqualTo(false);
            assertThat(compareScriptPage(query, column, code, 4).get("comparable")).isEqualTo(false);
            assertThat(compareScriptPage(query, column, "99999999", 0).get("comparable")).isEqualTo(false);
        }
    }

    private Map<String, Object> compareScriptPage(String query, String column, String code, int offset) {
        // Fixed synthetic values only; psql quotes identifiers and literals in the actual script.
        return jdbcTemplate.queryForMap(query.replace(":\"comparison_column\"", column)
                .replace(":'code'", "'" + code + "'")
                .replace(":'deep_offset'", Integer.toString(offset)));
    }

    @Test
    void compatibilityExpressionUsesSameTrimmedNumericKeyAsDatabase() {
        jdbcTemplate.update("INSERT INTO app.mr_scan(bah,filename,folder,uploadflag,pages) VALUES (' 00123 ','trimmed.jpg','synthetic',1,1)");
        assertThat(scanMapper.findBAH("123", "123")).extracting(Scan::getFilename).contains("trimmed.jpg");
    }

    @Test
    void nonemptyShortLegacyPageAndCountUseTheSamePredicate() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan(bah,filename,folder,uploadflag,pages)
                VALUES ('765401','count-tail-a.jpg','synthetic',1,1),
                       ('765402','count-tail-b.jpg','synthetic',1,2),
                       ('765403','count-tail-c.jpg','synthetic',1,3),
                       ('765404','count-tail-d.jpg','synthetic',1,4),
                       ('765405','count-tail-e.jpg','synthetic',1,5),
                       ('765406','count-tail-deleted.jpg','synthetic',0,6),
                       ('765407','other.jpg','synthetic',1,7)
                """);
        ScanRequest request = new ScanRequest();
        request.setFilename("count-tail-");
        request.setUploadFlag(1);
        List<Scan> tail = scanMapper.findByConditionWithPagination(request, 4, 2);
        assertThat(tail).extracting(Scan::getFilename).containsExactly("count-tail-e.jpg");
        assertThat(scanMapper.countByCondition(request)).isEqualTo(4L + tail.size());
        assertThat(scanMapper.findByConditionWithPagination(request, 6, 2)).isEmpty();
        assertThat(scanMapper.countByCondition(request)).isEqualTo(5L);
    }

    @Test
    @DisplayName("在 PostgreSQL 16 上应用全部 Flyway 迁移")
    void appliesAllFlywayMigrationsOnPostgresql16() {
        String serverVersion = jdbcTemplate.queryForObject("SHOW server_version", String.class);
        MigrationInfo[] applied = flyway.info().applied();

        assertThat(serverVersion).startsWith("16.");
        assertThat(applied).isNotEmpty().allSatisfy(migration ->
                assertThat(migration.getState().isApplied()).isTrue());
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test
    @DisplayName("通过真实 PostgreSQL 执行有限 ScanMapper 模糊查询")
    void queriesScanWithPostgresqlConcatenationOperator() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan
                    (brxh, bah, sjh, filename, btype, pages, openerno, uploaddate, uploadflag, folder)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                "605746", "00789508", "SJH001", "test.jpg", 1, 2,
                "OP001", "2026-07-13", 1, "25.03.15");

        ScanRequest request = new ScanRequest();
        request.setBah("7895");

        List<Scan> results = scanMapper.findByCondition(request, 100);

        assertThat(results).singleElement().satisfies(scan -> {
            assertThat(scan.getBah()).isEqualTo("00789508");
            assertThat(scan.getFilename()).isEqualTo("test.jpg");
        });
    }

    @Test
    @DisplayName("游标查询仅返回 afterId 之后的记录")
    void queriesScanAfterId() {
        List<Integer> insertedIds = jdbcTemplate.queryForList("""
                INSERT INTO app.mr_scan
                    (brxh, bah, filename, pages, uploadflag, folder)
                VALUES
                    ('1', '00000001', '1.jpg', 1, 1, '25.03.15'),
                    ('2', '00000002', '2.jpg', 2, 1, '25.03.15')
                RETURNING id
                """, Integer.class);

        List<Scan> results = scanMapper.findAfterId(insertedIds.getFirst(), 10);

        assertThat(results).extracting(Scan::getId)
                .contains(insertedIds.getLast()).doesNotContain(insertedIds.getFirst());
    }

    @Test
    @DisplayName("通过 mr_archive 解析 archive_id 并只读取有效影像")
    void queriesActiveScansByResolvedArchiveId() {
        Long archiveId = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_archive (bah, sjh)
                VALUES ('00789508', '00000123')
                RETURNING id
                """, Long.class);
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan
                    (archive_id, brxh, bah, sjh, filename, pages, uploadflag, folder)
                VALUES
                    (?, '605746', '00789508', '00000123', 'active.jpg', 2, 1, '25.03.15'),
                    (?, '605746', '00789508', '00000123', 'deleted.jpg', 1, 0, '25.03.15')
                """, archiveId, archiveId);

        Long resolvedArchiveId = scanMapper.resolveArchiveId("00789508", "");
        List<Scan> results = scanMapper.findActiveByArchiveId(resolvedArchiveId);

        assertThat(resolvedArchiveId).isEqualTo(archiveId);
        assertThat(results).singleElement().satisfies(scan -> {
            assertThat(scan.getArchiveId()).isEqualTo(archiveId);
            assertThat(scan.getFilename()).isEqualTo("active.jpg");
            assertThat(scan.getUploadFlag()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("主档保留短编号时可通过兼容搜索词进入快速路径")
    void resolvesArchiveIdAcrossPaddingFormats() {
        Long archiveId = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_archive (bah)
                VALUES ('54321')
                RETURNING id
                """, Long.class);
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan
                    (archive_id, brxh, bah, filename, pages, uploadflag, folder)
                VALUES (?, '605746', '54321', 'mixed-format.jpg', 1, 1, '25.03.15')
                """, archiveId);

        Long exactArchiveId = scanMapper.resolveArchiveId("00054321", "");
        Long compatibleArchiveId = scanMapper.resolveArchiveIdBySearchCode("54321", "");
        List<Scan> results = scanMapper.findActiveByArchiveId(compatibleArchiveId);

        assertThat(exactArchiveId).isNull();
        assertThat(compatibleArchiveId).isEqualTo(archiveId);
        assertThat(results).extracting(Scan::getFilename)
                .containsExactly("mixed-format.jpg");
    }

    @Test
    @DisplayName("兼容查询排除已经软删除的影像")
    void legacyLookupExcludesSoftDeletedScans() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan
                    (brxh, bah, filename, pages, uploadflag, folder)
                VALUES
                    ('605746', '00990001', 'active-legacy.jpg', 2, 1, '25.03.15'),
                    ('605746', '00990001', 'deleted-legacy.jpg', 1, 0, '25.03.15')
                """);

        List<Scan> results = scanMapper.findByCode("00990001", "990001", "", "");

        assertThat(results).extracting(Scan::getFilename)
                .containsExactly("active-legacy.jpg");
    }

    @Test
    @DisplayName("迁移统计区分待迁移、等待上架号和失败重试")
    void migrationStatsUseOssKeyAndSjhAsSourceOfTruth() {
        Map<String, Object> baseline = scanMapper.countMigrationStats();
        Map<String, Object> before = baseline == null ? Map.of() : baseline;
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan
                    (brxh, bah, sjh, filename, pages, uploadflag, folder, oss_url, migration_status)
                VALUES
                    ('1', '00991001', '11110001', 'migrated.jpg', 1, 1, '25.03.15',
                     'medical-records/1111/11110001-00991001/migrated.jpg', NULL),
                    ('2', '00991002', '22220002', 'retry.jpg', 1, 1, '25.03.15', NULL, 'retry_wait'),
                    ('3', '00991003', '33330003', 'failed.jpg', 1, 1, '25.03.15', NULL, 'failed'),
                    ('4', '00991004', '44440004', 'pending.jpg', 1, 1, '25.03.15', NULL, NULL),
                    ('5', '00991005', NULL, 'waiting.jpg', 1, 1, '25.03.15', NULL, NULL)
                """);

        // JDBC fixture writes do not invalidate the MyBatis session cache.
        sqlSession.clearCache();
        Map<String, Object> stats = scanMapper.countMigrationStats();

        assertThat(((Number) stats.get("total")).longValue()
                - ((Number) before.getOrDefault("total", 0)).longValue()).isEqualTo(5);
        assertThat(((Number) stats.get("migrated")).longValue()
                - ((Number) before.getOrDefault("migrated", 0)).longValue()).isEqualTo(1);
        assertThat(((Number) stats.get("failed")).longValue()
                - ((Number) before.getOrDefault("failed", 0)).longValue()).isEqualTo(1);
        assertThat(((Number) stats.get("retry_wait")).longValue()
                - ((Number) before.getOrDefault("retry_wait", 0)).longValue()).isEqualTo(1);
        assertThat(((Number) stats.get("pending")).longValue()
                - ((Number) before.getOrDefault("pending", 0)).longValue()).isEqualTo(2);
        assertThat(((Number) stats.get("waiting_sjh")).longValue()
                - ((Number) before.getOrDefault("waiting_sjh", 0)).longValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("原子领取跳过已迁移、未到期重试和缺少上架号记录")
    void atomicClaimOnlyUpdatesEligibleRows() {
        Integer migratedId = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan
                    (brxh, bah, sjh, filename, pages, uploadflag, folder, oss_url, migration_status)
                VALUES
                    ('1', '00992001', '11110001', 'migrated.jpg', 1, 1, '25.03.15',
                     'medical-records/existing.jpg', 'not_migrated')
                RETURNING id
                """, Integer.class);
        Integer futureRetryId = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan
                    (brxh, bah, sjh, filename, pages, uploadflag, folder, migration_status, migration_next_retry_at)
                VALUES
                    ('2', '00992002', '22220002', 'retry.jpg', 1, 1, '25.03.15',
                     'retry_wait', NOW() + INTERVAL '10 minutes')
                RETURNING id
                """, Integer.class);
        Integer waitingSjhId = jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan
                    (brxh, bah, sjh, filename, pages, uploadflag, folder, migration_status)
                VALUES
                    ('3', '00992003', NULL, 'waiting.jpg', 1, 1, '25.03.15', 'waiting_sjh')
                RETURNING id
                """, Integer.class);

        assertThat(scanMapper.markMigrationStarted(scanMapper.findById(migratedId),"test-claim")).isZero();
        assertThat(scanMapper.markMigrationStarted(scanMapper.findById(futureRetryId),"test-claim")).isZero();
        assertThat(scanMapper.markMigrationStarted(scanMapper.findById(waitingSjhId),"test-claim")).isZero();

        jdbcTemplate.update("UPDATE app.mr_scan SET sjh = '33330003' WHERE id = ?", waitingSjhId);
        assertThat(scanMapper.markMigrationStarted(scanMapper.findById(waitingSjhId),"test-claim")).isEqualTo(1);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT migration_status FROM app.mr_scan WHERE id = ?",
                String.class,
                migratedId
        )).isEqualTo("not_migrated");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT migration_status FROM app.mr_scan WHERE id = ?",
                String.class,
                futureRetryId
        )).isEqualTo("retry_wait");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT migration_status FROM app.mr_scan WHERE id = ?",
                String.class,
                waitingSjhId
        )).isEqualTo("migrating");
    }

    @Test
    void migrationPollingReadsOnlyControlFields() {
        var statement = sqlSession.getConfiguration()
                .getMappedStatement(MigrationJobMapper.class.getName() + ".findExecutionState");
        assertThat(statement.getBoundSql(1L).getSql().toLowerCase(java.util.Locale.ROOT))
                .matches("select status, cancel_requested, pause_requested from (app[.])?migration_job where id = [?]");
    }

    @Test
    @DisplayName("进度更新不会覆盖并发写入的取消状态")
    void progressUpdatePreservesCancellationState() {
        MigrationJob job = new MigrationJob();
        job.setStatus("pending");
        job.setMode("pilot");
        job.setRequestedCount(10L);
        job.setMaxScanId(100);
        job.setCancelRequested(false);
        job.setTotalCount(10L);
        job.setProcessedCount(0L);
        job.setFailedCount(0L);
        job.setRate(BigDecimal.ZERO);
        job.setCreatedBy("test");
        migrationJobMapper.insert(job);

        assertThat(migrationJobMapper.markRunning(job.getId(), new Date())).isEqualTo(1);
        assertThat(migrationJobMapper.requestCancel(job.getId())).isEqualTo(1);
        migrationJobMapper.updateProgress(job.getId(), 3, 1, new BigDecimal("30.00"));

        var state = migrationJobMapper.findExecutionState(job.getId());
        assertThat(state.status()).isEqualTo("cancelling");
        assertThat(state.cancelRequested()).isTrue();
        assertThat(state.pauseRequested()).isFalse();
        // Direct JDBC in this transaction bypasses MyBatis. Polling must not reuse the previous result.
        jdbcTemplate.update("update app.migration_job set pause_requested = true where id = ?", job.getId());
        assertThat(migrationJobMapper.findExecutionState(job.getId()).pauseRequested()).isTrue();
        jdbcTemplate.update("update app.migration_job set pause_requested = false where id = ?", job.getId());
        assertThat(migrationJobMapper.findExecutionState(job.getId()).pauseRequested()).isFalse();
        MigrationJob updated = migrationJobMapper.findById(job.getId());
        assertThat(updated.getStatus()).isEqualTo("cancelling");
        assertThat(updated.getCancelRequested()).isTrue();
        assertThat(updated.getProcessedCount()).isEqualTo(3);
        assertThat(updated.getFailedCount()).isEqualTo(1);

        migrationJobMapper.complete(
                job.getId(),
                "completed",
                10,
                3,
                1,
                new BigDecimal("30.00"),
                null,
                new Date()
        );
        MigrationJob completed = migrationJobMapper.findById(job.getId());
        assertThat(completed.getStatus()).isEqualTo("cancelled");
        assertThat(completed.getCancelRequested()).isTrue();
    }

    @Test
    void sparseCursorKeepsOrderAndMatchesDeepCompatibilityPage() throws Exception {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan(bah,sjh,filename,folder,uploadflag,pages)
                SELECT CASE WHEN n%97=0 THEN '00098761' ELSE '987610' END, '8765',
                       'r4-'||n||'.jpg','synthetic',1,1 FROM generate_series(1,12000) n
                """);
        var request = new ScanRequest();
        request.setBah("98761");
        request.setSjh("8765");
        var expected = jdbcTemplate.queryForList("""
                SELECT id FROM app.mr_scan WHERE bah='00098761' AND sjh='8765' ORDER BY id
                """, Integer.class);
        var actual = new java.util.ArrayList<Integer>();
        int after = 0;
        for (int page = 0; page < 15; page++) {
            var rows = scanMapper.findByConditionAfterId(request, after, 11);
            if (rows.isEmpty()) break;
            rows.forEach(row -> actual.add(row.getId()));
            after = rows.getLast().getId();
        }
        assertThat(actual).hasSize(123).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
        request.setFilename("r4-");
        var deep = scanMapper.findByConditionWithPagination(request, 11000, 21);
        var prior = scanMapper.findByConditionWithPagination(request, 10999, 1).getFirst();
        assertThat(scanMapper.findLegacyConditionAfterId(request, prior.getId(), 21))
                .extracting(Scan::getId).hasSize(21).containsExactlyElementsOf(deep.stream().map(Scan::getId).toList());
        // 更新临时测试库统计，避免刚批量插入时仍按空表估算。
        jdbcTemplate.execute("ANALYZE app.mr_scan");
        // 仅输出合成样本的计划计数，不输出 SQL、参数或行内容。计划选择随统计信息而变化。
        String compatible = "SELECT * FROM app.mr_scan WHERE bah LIKE '%98761%' AND sjh LIKE '%8765%' AND filename LIKE '%r4-%'";
        record Probe(String label, String sql, int expectedRows) {}
        for (var probe : List.of(
                new Probe("deep-offset", compatible + " ORDER BY id LIMIT 21 OFFSET 11000", 21),
                new Probe("deep-cursor", compatible + " AND id > " + prior.getId() + " ORDER BY id LIMIT 21", 21),
                new Probe("sparse", "SELECT * FROM app.mr_scan WHERE app.numeric_code_key(bah)=app.numeric_code_key('98761')"
                        + " AND app.numeric_code_key(sjh)=app.numeric_code_key('8765') ORDER BY id LIMIT 21", 21),
                new Probe("empty", compatible + " AND filename LIKE '%never-present%' ORDER BY id LIMIT 21", 0))) {
            String json = jdbcTemplate.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) " + probe.sql(), String.class);
            var root = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json).get(0);
            var plan = root.get("Plan");
            assertThat(plan.get("Actual Rows").asInt()).isEqualTo(probe.expectedRows());
            var nodes = plan.findValues("Node Type");
            int visited = plan.findValues("Rows Removed by Filter").stream().mapToInt(n -> n.asInt()).sum();
            System.out.printf("MRR_SCAN_SAMPLE %s nodes=%s filtered=%d hits=%s reads=%s ms=%s%n",
                    probe.label(), nodes, visited, plan.get("Shared Hit Blocks"), plan.get("Shared Read Blocks"),
                    root.get("Execution Time"));
        }
        var source = jdbcTemplate.getDataSource();
        if (source instanceof com.zaxxer.hikari.HikariDataSource pool) {
            var stats = pool.getHikariPoolMXBean();
            System.out.printf("MRR_SCAN_POOL active=%d waiting=%d total=%d%n",
                    stats.getActiveConnections(), stats.getThreadsAwaitingConnection(), stats.getTotalConnections());
        }
        request.setFilename("r4-never-present");
        assertThat(scanMapper.findLegacyConditionAfterId(request, 0, 21)).isEmpty();
    }
}
