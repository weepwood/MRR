package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ArchiveRecordController;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.service.ArchiveRecordService;
import com.weepwood.imgapi.service.impl.ArchiveRecordServiceImpl;
import com.weepwood.imgapi.service.QueryDiagnosticsService;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@MybatisTest
@Import(ArchiveRecordServiceImpl.class)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@DisplayName("病案主档组合查询与 Mapper 边界 PostgreSQL 16 集成测试")
class ArchiveLookupBoundaryPostgresqlIT extends PostgresqlIntegrationTestSupport {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ScanMapper scanMapper;

    @Autowired
    private org.apache.ibatis.session.SqlSession sqlSession;

    @Autowired
    private com.weepwood.imgapi.mapper.ArchiveRecordMapper archiveRecordMapper;

    @Autowired
    private ArchiveRecordService archiveRecords;

    @Test
    void legacyResolutionCannotCreateAnArchive() {
        Long existing = insertArchive("10007000","00707000");
        assertThat(archiveRecords.resolveArchiveId("10007000","00707000",false)).isEqualTo(existing);
        assertThat(archiveRecords.resolveArchiveId("10007001","00707001",false)).isNull();
        assertThatThrownBy(() -> archiveRecords.resolveArchiveId("10007001","00707001",true))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.mr_archive WHERE sjh='00707001'",Long.class)).isZero();
    }

    @Test
    void archiveIdCannotHideAllUnlinkedPages() {
        insertScan("00008376",null,"old.jpg",1,"detached");
        Long id = insertArchive("8376",null);
        assertIncomplete(() -> archiveRecords.findScans(id));
    }

    @Test
    void partialLinkNeverLooksLikeACompleteArchiveOrExport() {
        // A legacy page predates the master. Its padded code remains unchanged.
        insertScan("00008371", null, "legacy.jpg", 2, "partial");
        Long archive = insertArchive("8371", null);
        insertScan("8371", null, "linked.jpg", 1, "partial");
        assertThat(scanMapper.findActiveByArchiveId(archive)).hasSize(1);
        var service = reads();
        assertIncomplete(() -> archiveRecords.findScans(archive));
        assertIncomplete(() -> service.getImageLookupByBAH("8371", "8371"));
        assertIncomplete(() -> service.getImageLookupByCode("8371", "8371", "", ""));
        assertIncomplete(() -> service.getFreshImageListByCode("8371", "8371", "", ""));
        assertIncomplete(() -> service.getFreshExportImagesByCode("8371", "8371", "", "", 2));
        assertIncomplete(() -> service.getLinkedArchiveExportSummaryByCode("8371", "8371", "", ""));
        assertThat(jdbcTemplate.update("UPDATE app.mr_scan SET archive_id=? WHERE folder='partial' AND archive_id IS NULL", archive)).isOne();
        sqlSession.clearCache(); // direct JDBC write in the same test transaction
        assertThat(archiveRecords.findScans(archive)).hasSize(2);
        assertThat(service.getFreshImageListByCode("8371","8371","","")).extracting(Scan::getPages).containsExactly(1,2);
        assertThat(service.getLinkedArchiveExportSummaryByCode("8371","8371","","").itemCount()).isEqualTo(2);
    }

    @Test
    void shelfProbeIgnoresInactiveRowsAndOtherStaysButRejectsAnotherOwner() {
        Long master = insertArchive("10000811","00008372");
        Long other = insertArchive("10000811","00008373");
        insertScan("10000811","00008372","a.jpg",1,"partial-shelf");
        insertScan("10000811","00008373","b.jpg",1,"partial-shelf");
        LegacyArchiveRows.update(jdbcTemplate, """
                INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,pages,uploadflag)
                VALUES (?, '10000811', '8372', 'other-owner.jpg', 2, 0)
                """,other);
        var service = reads();
        assertThat(service.getImageLookupByCode("","","8372","8372").archiveId()).isEqualTo(master);
        jdbcTemplate.update("UPDATE app.mr_scan SET uploadflag=1 WHERE archive_id=? AND pages=2",other);
        sqlSession.clearCache();
        assertIncomplete(() -> service.getFreshImageListByCode("10000811","10000811","8372","8372"));
        assertIncomplete(() -> service.getFreshExportImagesByCode("10000811","10000811","8372","8372", 2));
        assertIncomplete(() -> service.getLinkedArchiveExportSummaryByCode("","","8372","8372"));
    }

    @Test
    void explicitLowShelfDoesNotHideAnOlderImplicitPage() {
        insertScan("00008374",null,"implicit.jpg",1,"low-shelf");
        insertArchive("8374","8374");
        insertScan("8374","8374","explicit.jpg",2,"low-shelf");
        assertIncomplete(() -> reads().getImageLookupByCode("","","8374","8374"));
        assertIncomplete(() -> reads().getLinkedArchiveExportSummaryByCode("8374","8374","8374","8374"));
    }

    private static void assertIncomplete(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(409)).hasMessageContaining("关联不完整");
    }

    @Test
    void archiveDetailRoutesPreserveCompatibilityFieldsForAuthorizedReaders() throws Exception {
        long id = insertArchive("10000104", "00001941");
        jdbcTemplate.update("""
                UPDATE app.mr_archive SET patient_id='synthetic-registration', patient_name='synthetic-name',
                    inpatient_department='synthetic-department', device_id='synthetic-device',
                    operator_no='synthetic-operator', archive_type='synthetic-type',
                    archive_date=DATE '2026-01-01', discharge_date=DATE '2026-01-02', page_count=6
                WHERE id=?
                """, id);
        insertScan("10000104", "00001941", "active-legacy.jpg", 4, "synthetic-folder");
        insertScan("10000104", "00001941", "inactive-legacy.jpg", 9, "synthetic-folder", 0);

        var controller = MockMvcBuilders.standaloneSetup(new ArchiveRecordController(archiveRecords))
                .addInterceptors(new AuthorizationInterceptor()).build();
        var reader = new AuthSession();
        reader.setPermissions(List.of("record:read"));
        var wrongRole = new AuthSession();
        wrongRole.setPermissions(List.of("log:read"));
        String detail = "/api/v1/archive-records/" + id;
        String session = AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE;
        controller.perform(get(detail)).andExpect(status().isUnauthorized());
        controller.perform(get(detail).requestAttr(session, wrongRole)).andExpect(status().isForbidden());
        for (var request : List.of(get(detail), get("/api/v1/archive-records/resolve")
                .param("bah", "10000104").param("sjh", "00001941"))) {
            controller.perform(request.requestAttr(session, reader))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "private, no-store"))
                    .andExpect(jsonPath("$.data.id").value(id))
                    .andExpect(jsonPath("$.data.patientName").value("synthetic-name"))
                    .andExpect(jsonPath("$.data.patientId").value("synthetic-registration"))
                    .andExpect(jsonPath("$.data.inpatientDepartment").value("synthetic-department"))
                    .andExpect(jsonPath("$.data.deviceId").value("synthetic-device"))
                    .andExpect(jsonPath("$.data.operatorNo").value("synthetic-operator"))
                    .andExpect(jsonPath("$.data.archiveType").value("synthetic-type"))
                    .andExpect(jsonPath("$.data.pageCount").value(6))
                    .andExpect(jsonPath("$.data.scanCount").value(1))
                    .andExpect(jsonPath("$.data.scanPageCount").value(4))
                    .andExpect(jsonPath("$.meta.attributeSource").value("LEGACY_MASTER_PROJECTION"))
                    .andExpect(jsonPath("$.meta.sourceStatisticsIdSemantics").value("LEGACY_BACKFILL_ANCHOR"));
        }
        controller.perform(get(detail + "/scans").requestAttr(session, reader))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].filename").value("active-legacy.jpg"))
                .andExpect(jsonPath("$.data[0].folder").doesNotExist());
    }

    @Test
    void legacyScanListKeepsEmptyAndUnknownDistinctAndRejectsMixedSources() {
        long id = insertArchive("10000105", "00001951");
        long empty = insertArchive("10000106", "00001961");
        assertThat(archiveRecords.findScans(empty)).isEmpty();
        assertThat(archiveRecords.findScans(Long.MAX_VALUE)).isNull();

        LegacyArchiveRows.update(jdbcTemplate, """
                INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,uploadflag)
                VALUES (?,'10000105','00001951','matching.jpg',1),
                       (?,'10000105','00001952','wrong-shelf.jpg',1)
                """, id, id);
        assertThatThrownBy(() -> archiveRecords.findScans(id))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
    }

    @Test
    @DisplayName("重复病案号缺少上架号时拒绝猜测，提供上架号后精确解析")
    void resolvesBySjhWhenBahIsAmbiguous() {
        Long firstArchiveId = insertArchive("10000000", "00001111");
        Long secondArchiveId = insertArchive("10000000", "00002222");

        assertThat(scanMapper.resolveArchiveId("10000000", "")).isNull();
        assertThat(scanMapper.resolveArchiveId("10000000", "00001111"))
                .isEqualTo(firstArchiveId);
        assertThat(scanMapper.resolveArchiveId("10000000", "00002222"))
                .isEqualTo(secondArchiveId);
    }

    @Test
    @DisplayName("非空上架号在数据库层保持唯一")
    void rejectsDuplicateSjhEvenWhenBahDiffers() {
        insertArchive("10000001", "00003333");

        // The BEFORE guard now rejects competing identities before the unique index is reached.
        assertThatThrownBy(() -> insertArchive("10000002", "00003333"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOfSatisfying(java.sql.SQLException.class,
                        e -> assertThat(e.getSQLState()).isEqualTo("23M01"));
    }

    @Test
    @DisplayName("病案号完全相同时仍由原唯一索引阻止重复上架号")
    void exactDuplicateStillEnforcedByOriginalUniqueIndex() {
        insertArchive("10000001", "00003333");
        assertThatThrownBy(() -> insertArchive("10000001", "00003333"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ux_mr_archive_sjh");
    }

    @Test
    @DisplayName("同时提供病案号和上架号时兼容查询必须满足组合条件")
    void legacyLookupRequiresBothCodesWhenBothAreProvided() {
        insertScan("10000010", "00001001", "match.jpg", 1, "combination-boundary");
        insertScan("10000010", "00001002", "same-bah.jpg", 2, "combination-boundary");
        insertScan("10000011", "00001001", "same-sjh.jpg", 3, "combination-boundary");
        insertScan("10000010", "00001001", "deleted.jpg", 4, "combination-boundary", 0);

        List<Scan> results = scanMapper.findByCode(
                "10000010",
                "10000010",
                "00001001",
                "1001"
        );

        assertThat(results).extracting(Scan::getFilename)
                .containsExactly("match.jpg");
    }

    @Test
    @DisplayName("历史补零形成多个等价上架号时兼容解析返回空")
    void compatibleSjhLookupRejectsEquivalentDuplicates() {
        Long shortCodeArchiveId = insertArchive("10000020", "1234");
        Long paddedCodeArchiveId = LegacyArchiveRows.queryForObject(jdbcTemplate, "insert into app.mr_archive(bah,sjh) values(?,?) returning id", Long.class, "10000021", "00001234");

        assertThat(scanMapper.resolveArchiveIdBySearchCode("", "1234")).isNull();
        assertThat(scanMapper.resolveArchiveId("", "1234"))
                .isEqualTo(shortCodeArchiveId);
        assertThat(scanMapper.resolveArchiveId("", "00001234"))
                .isEqualTo(paddedCodeArchiveId);

        assertThatThrownBy(() -> reads().getFreshImageListByCode("", "", "1234", "1234"))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
        assertThatThrownBy(() -> reads().getLinkedArchiveExportSummaryByCode("", "", "1234", "1234"))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
    }

    @Test
    void foreignKeyDoesNotOverrideConflictingShelfOnScan() {
        Long archive = insertArchive("10000082", "00001821");
        insertScan("10000082", "00001821", "matching-encounter.jpg", 1, "identity-boundary");
        LegacyArchiveRows.update(jdbcTemplate, """
                INSERT INTO app.mr_scan(archive_id, bah, sjh, filename, pages, uploadflag)
                VALUES (?, '10000082', '00001822', 'different-encounter.jpg', 2, 1)
                """, archive);
        assertThat(scanMapper.findActiveByArchiveId(archive)).extracting(Scan::getFilename)
                .containsExactly("matching-encounter.jpg", "different-encounter.jpg");
        assertThatThrownBy(() -> reads().getFreshImageListByCode("10000082", "10000082", "1821", "1821"))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
    }

    @Test
    void exportQueriesApplyTheProbeInSqlWithoutChangingEncounterOrPageOrder() {
        Long archive = insertArchive("10000083", "00001831");
        insertScan("10000083", "00001831", "second.jpg", 2, "export-projection");
        insertScan("10000083", "00001831", "first.jpg", 1, "export-projection");
        insertScan("10000083", "00001831", "last.jpg", 3, "export-projection");
        insertScan("10000083", "00001831", "inactive.jpg", 4, "export-projection", 0);
        insertScan("10000083", "00001832", "other.jpg", 1, "export-projection");
        assertThat(jdbcTemplate.update("""
                UPDATE app.mr_scan SET file_size=23, source_type='NAS', source_node='synthetic-node',
                    source_ref='synthetic/first.jpg', oss_url='synthetic-key'
                WHERE archive_id=? AND pages=1
                """, archive)).isOne();
        var linked = scanMapper.findExportByArchiveId(archive, 2L).getFirst();
        var compatible = scanMapper.findExportByCode("10000083", "10000083", "1831", "1831", 2L).getFirst();
        assertThat(java.util.List.of(linked, compatible)).allSatisfy(scan -> {
            assertThat(scan.getId()).isPositive();
            assertThat(scan.getBah()).isEqualTo("10000083");
            assertThat(scan.getSjh()).isEqualTo("00001831");
            assertThat(scan.getPages()).isEqualTo(1);
            assertThat(scan.getSourceType()).isEqualTo("NAS");
            assertThat(scan.getSourceNode()).isEqualTo("synthetic-node");
            assertThat(scan.getSourceRef()).isEqualTo("synthetic/first.jpg");
            assertThat(scan.getOssUrl()).isEqualTo("synthetic-key");
            assertThat(scan.getFileSize()).isEqualTo(23L);
            assertThat(scan.getFolder()).isEqualTo("export-projection");
            assertThat(scan.getArchiveId()).isEqualTo(archive);
            assertThat(scan.getBrxh()).isEqualTo("BRXH-first.jpg");
            assertThat(scan.getUploadFlag()).isNull();
        });
        assertThat(scanMapper.findExportByArchiveId(archive, 2L)).extracting(Scan::getFilename)
                .containsExactly("first.jpg", "second.jpg");
        assertThat(scanMapper.findExportByCode("10000083", "10000083", "1831", "1831", 2L))
                .extracting(Scan::getFilename).containsExactly("first.jpg", "second.jpg");
        assertThat(scanMapper.findExportByCode("10000083", "10000083", "1831", "1831", 0L))
                .extracting(Scan::getFilename).containsExactly("first.jpg", "second.jpg", "last.jpg");
        assertThat(reads().getFreshExportImagesByCode("10000083", "10000083", "1831", "1831", 3))
                .extracting(Scan::getFilename).containsExactly("first.jpg", "second.jpg", "last.jpg");
        assertThatThrownBy(() -> reads().getFreshExportImagesByCode("10000083", "10000083", "1831", "1831", 1))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(413));
    }

    @Test
    void supportedShelfAliasStillFindsTheLinkedScan() {
        insertArchive("10000083", "00001831");
        insertScan("10000083", "00001831", "matching-encounter.jpg", 1, "identity-boundary");
        assertThat(reads().getFreshImageListByCode("10000083", "10000083", "1831", "1831"))
                .extracting(Scan::getFilename).containsExactly("matching-encounter.jpg");
    }

    @Test
    void diagnosticsDistinguishExactMatchFromAmbiguousCompatibilityKeys() {
        insertArchive("10000084", "1841");
        LegacyArchiveRows.queryForObject(jdbcTemplate, "insert into app.mr_archive(bah,sjh) values(?,?) returning id", Long.class, "10000085", "00001841");
        var service = new QueryDiagnosticsService(jdbcTemplate, new ConcurrentMapCacheManager("scanLookupByCode"));

        var steps = (List<?>) service.diagnose("", "1841").get("steps");
        assertThat(steps).extracting(step -> ((Map<?, ?>) step).get("code"),
                        step -> ((Map<?, ?>) step).get("status"))
                .contains(tuple("ARCHIVE_EXACT", "OK"), tuple("ARCHIVE_COMPAT", "AMBIGUOUS"));
    }

    @Test
    @DisplayName("病案号和上架号均为空时兼容查询不允许返回全表")
    void blankLegacyLookupDoesNotReturnAllRows() {
        insertScan("10000030", "00003001", "must-not-leak.jpg", 1, "blank-boundary");

        assertThat(scanMapper.findByCode("", "", "", "")).isEmpty();
    }

    @Test
    @DisplayName("分页查询保持稳定顺序并在越界偏移时返回空")
    void paginationIsStableAndSafePastEnd() {
        insertScan("10000040", "00004001", "page-1.jpg", 1, "pagination-boundary");
        insertScan("10000041", "00004002", "page-2.jpg", 2, "pagination-boundary");
        insertScan("10000042", "00004003", "page-3.jpg", 3, "pagination-boundary");

        ScanRequest request = new ScanRequest();
        request.setFolder("pagination-boundary");

        assertThat(scanMapper.countByCondition(request)).isEqualTo(3);
        assertThat(scanMapper.findByConditionWithPagination(request, 1, 2))
                .extracting(Scan::getFilename)
                .containsExactly("page-2.jpg", "page-3.jpg");
        assertThat(scanMapper.findByConditionWithPagination(request, 3, 2)).isEmpty();
    }

    @Test
    void archiveScanListMatchesActiveCountAndOnlyLoadsBusinessMetadata() {
        Long archive = insertArchive("10000050", "00005001");
        insertScan("10000050", "00005001", "active.jpg", 1, "synthetic-folder");
        insertScan("10000050", "00005001", "inactive.jpg", 2, "synthetic-folder", 0);
        jdbcTemplate.update("UPDATE app.mr_scan SET archive_id=?, source_type='LOCAL', source_ref='synthetic.jpg' WHERE bah='10000050'", archive);
        var detail = archiveRecordMapper.findById(archive);
        var rows = archiveRecordMapper.findScans(archive);
        assertThat(detail.getScanCount()).isEqualTo(1L);
        assertThat(rows).extracting(Scan::getFilename).containsExactly("active.jpg");
        assertThat(rows.getFirst().getArchiveId()).isEqualTo(archive);
        assertThat(rows.getFirst().getFolder()).isNull();
        assertThat(rows.getFirst().getSourceRef()).isNull();
        assertThat(rows.getFirst().getOssUrl()).isNull();
    }

    @Test
    void archiveDetailPreservesZeroAndNullPageAggregates() {
        Long archive = insertArchive("10000051", "00005002");
        Long emptyArchive = insertArchive("10000052", "00005003");
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan(archive_id,bah,sjh,pages,uploadflag)
                VALUES (?,'10000051','00005002',NULL,1),
                       (?,'10000051','00005002',8,0),
                       (?,'10000051','00005002',9,NULL),
                       (?,'10000052','00005003',32,0)
                """, archive, archive, archive, emptyArchive);

        var withNullPage = archiveRecordMapper.findById(archive);
        assertThat(withNullPage.getScanCount()).isEqualTo(1L);
        assertThat(withNullPage.getScanPageCount()).isZero();
        insertScan("10000051", "00005002", "active-second.jpg", 12, "synthetic-folder");
        var byCode = archiveRecordMapper.findByCode("10000051", "00005002");
        assertThat(byCode.getId()).isEqualTo(archive);
        assertThat(byCode.getScanCount()).isEqualTo(2L);
        assertThat(byCode.getScanPageCount()).isEqualTo(12L);

        var empty = archiveRecordMapper.findById(emptyArchive);
        assertThat(empty.getScanCount()).isZero();
        assertThat(empty.getScanPageCount()).isZero();
        assertThat(archiveRecordMapper.findById(-1L)).isNull();
    }

    private ScanServiceImpl reads() {
        return new ScanServiceImpl(scanMapper, mock(ImageTypeService.class), mock(MedicalAccess.class),
                new ConcurrentMapCacheManager());
    }

    private Long insertArchive(String bah, String sjh) {
        return jdbcTemplate.queryForObject("""
                insert into app.mr_archive (bah, sjh)
                values (?, ?)
                returning id
                """, Long.class, bah, sjh);
    }

    private void insertScan(String bah, String sjh, String filename, int pages, String folder) {
        insertScan(bah, sjh, filename, pages, folder, 1);
    }

    private void insertScan(
            String bah,
            String sjh,
            String filename,
            int pages,
            String folder,
            int uploadFlag
    ) {
        jdbcTemplate.update("""
                insert into app.mr_scan
                    (brxh, bah, sjh, filename, pages, uploadflag, folder)
                values (?, ?, ?, ?, ?, ?, ?)
                """,
                "BRXH-" + filename,
                bah,
                sjh,
                filename,
                pages,
                uploadFlag,
                folder
        );
    }
}
