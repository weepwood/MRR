package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.dto.req.ArchiveBoxRecordRequest;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.ArchiveBoxDataExchangeService;
import com.weepwood.imgapi.service.ArchiveBoxRecordService;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.StatisticsDataExchangeService;
import com.weepwood.imgapi.service.impl.ArchiveBoxRecordServiceImpl;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 扫描写入、主档相关导入及装箱操作的查询缓存事务边界。
 */
@MybatisTest
@Import({
        TabularImportFileReader.class,
        ScanDataExchangeService.class,
        ArchiveBoxDataExchangeService.class,
        StatisticsDataExchangeService.class,
        ArchiveBoxRecordServiceImpl.class,
        ScanServiceImpl.class,
        CacheConfig.class
})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@DisplayName("扫描记录导入后清理查询缓存 PostgreSQL 集成测试")
class ScanImportCacheInvalidationPostgresqlIT extends PostgresqlIntegrationTestSupport {


    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ScanDataExchangeService scanDataExchangeService;

    @Autowired
    private ScanService scanService;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private StatisticsDataExchangeService statisticsImport;

    @Autowired
    private ArchiveBoxDataExchangeService boxImport;

    @Autowired
    private ArchiveBoxRecordService boxRecords;

    @MockitoBean
    private ImageTypeService imageTypeService;

    @MockitoBean
    private com.weepwood.imgapi.security.MedicalAccess medicalAccess;

    @BeforeEach
    void resetTablesAndCaches() {
        resetTables();
        for (String name : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    /**
     * 集成测试共享同一个数据库实例，部分既有用例（如 {@code ScanMapperPostgresqlIT}）
     * 假定 {@code mr_scan} 为空。本类不清理就会让它们的行数断言失败，因此用完即清。
     */
    @AfterEach
    void removeImportedRows() {
        resetTables();
    }

    private void resetTables() {
        jdbcTemplate.execute("""
                truncate table app.mr_archive_box_record, app.mr_scan,
                               app.mr_statistics, app.mr_archive
                restart identity cascade
                """);
    }

    @Test
    @DisplayName("导入更新扫描记录后，按病案号查询立即返回新数据而非缓存旧数据")
    void evictsScanLookupCacheAfterImport() throws Exception {
        importScans(false, """
                sjh,bah,brxh,folder,filename,btype,filesize
                00000001,1,B1,F1,a.jpg,0,10
                """);

        ArchiveLookupResult first = scanService.getImageLookupByBAH("1", "1");
        assertThat(first.resultCount()).isEqualTo(1);
        assertThat(lookupCache().get("1:1"))
                .as("预热断言：首次查询结果应已写入 scanLookupByBah 缓存")
                .isNotNull();

        DataExchangeImportResult result = importScans(false, """
                sjh,bah,brxh,folder,filename,btype,filesize
                00000001,1,B1,F1,a.jpg,,99
                00000001,1,B1,F1,b.jpg,0,20
                """);
        assertThat(result.canImport()).isTrue();
        assertThat(result.insertedRows()).isEqualTo(1);
        assertThat(result.updatedRows()).isEqualTo(1);

        ArchiveLookupResult second = scanService.getImageLookupByBAH("1", "1");
        assertThat(second.resultCount())
                .as("导入提交后应立即看到新增的扫描记录，而不是缓存中的旧结果")
                .isEqualTo(2);
        assertThat(second.scans())
                .filteredOn(scan -> "a.jpg".equals(scan.getFilename()))
                .first()
                .satisfies(scan -> {
                    assertThat(scan.getBtype()).isZero();
                    assertThat(scan.getFileSize()).isEqualTo(99L);
                });
    }

    @Test
    void concurrentRealPostgresLookupsAcrossKeysRemainConsistentAfterImport() throws Exception {
        importScans(false, """
                sjh,bah,brxh,folder,filename,btype,filesize
                00000001,1,B1,F1,a.jpg,0,10
                00000002,2,B2,F2,b.jpg,0,20
                """);
        var workers = java.util.concurrent.Executors.newFixedThreadPool(16);
        try {
            for (int round = 0; round < 2; round++) {
                long expectedSize = round == 0 ? 10L : 99L;
                if (round == 1) {
                    var imported = importScans(false, """
                            sjh,bah,brxh,folder,filename,btype,filesize
                            00000001,1,B1,F1,a.jpg,,99
                            """);
                    assertThat(imported.updatedRows()).isEqualTo(1);
                }
                var start = new java.util.concurrent.CountDownLatch(1);
                var tasks = new java.util.ArrayList<java.util.concurrent.Future<ArchiveLookupResult>>();
                for (int i = 0; i < 64; i++) {
                    String code = i % 2 == 0 ? "1" : "2";
                    tasks.add(workers.submit(() -> {
                        if (!start.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("start");
                        return scanService.getImageLookupByBAH(code, code);
                    }));
                }
                start.countDown();
                for (int i = 0; i < tasks.size(); i++) {
                    var result = tasks.get(i).get(10, java.util.concurrent.TimeUnit.SECONDS);
                    long size = i % 2 == 0 ? expectedSize : 20L;
                    String filename = i % 2 == 0 ? "a.jpg" : "b.jpg";
                    assertThat(result.scans()).singleElement().satisfies(scan -> {
                        assertThat(scan.getFilename()).isEqualTo(filename);
                        assertThat(scan.getBtype()).isZero();
                        assertThat(scan.getFileSize()).isEqualTo(size);
                    });
                }
            }
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void ordinaryScanUpdateEvictsOnlyAtOuterCommitAndPreservesCacheOnRollback() throws Exception {
        seedTwoLookups();
        int id = scanService.getImageLookupByBAH("1", "1").scans().getFirst().getId();
        var idCache = cacheManager.getCache(CacheConfig.SCAN_BY_ID);
        assertThat(scanService.findById(id).getFilename()).isEqualTo("a.jpg");
        assertThat(idCache.get(id)).isNotNull();

        var reader = Executors.newSingleThreadExecutor();
        try {
            for (boolean rollback : new boolean[]{true, false}) {
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    updateFilename(id, "updated.jpg");
                    assertThat(scanService.findById(id).getFilename()).isEqualTo("updated.jpg");
                    assertThat(idCache.get(id, Scan.class)).isNotNull()
                            .extracting(Scan::getFilename).isEqualTo("a.jpg");
                    assertThat(readFilename(reader, id)).isEqualTo("a.jpg");
                    if (rollback) status.setRollbackOnly();
                });
                if (rollback) {
                    assertThat(idCache.get(id, Scan.class)).isNotNull()
                            .extracting(Scan::getFilename).isEqualTo("a.jpg");
                    assertThat(readFilename(reader, id)).isEqualTo("a.jpg");
                    assertThat(jdbcTemplate.queryForObject("select filename from app.mr_scan where id = ?",
                            String.class, id)).isEqualTo("a.jpg");
                } else {
                    assertThat(idCache.get(id)).isNull();
                    assertThat(lookupCache().get("1:1")).isNull();
                    assertThat(readFilename(reader, id)).isEqualTo("updated.jpg");
                }
            }
        } finally {
            reader.shutdownNow();
        }
    }

    @Test
    void requiresNewCommitInvalidatesIndependentlyOfOuterRollback() {
        seedTwoLookups();
        int firstId = scanService.getImageLookupByBAH("1", "1").scans().getFirst().getId();
        int secondId = scanService.getImageLookupByBAH("2", "2").scans().getFirst().getId();
        var inner = new TransactionTemplate(transactions);
        inner.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        var reader = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(outer -> {
                updateFilename(firstId, "rolled-back.jpg");
                assertThat(lookupCache().get("1:1")).isNotNull();
                inner.executeWithoutResult(status -> updateFilename(secondId, "committed.jpg"));
                assertThat(lookupCache().get("1:1")).isNull();
                assertThat(readFilename(reader, firstId)).isEqualTo("a.jpg");
                assertThat(readFilename(reader, secondId)).isEqualTo("committed.jpg");
                outer.setRollbackOnly();
            });
            var idCache = cacheManager.getCache(CacheConfig.SCAN_BY_ID);
            assertThat(idCache.get(firstId, Scan.class)).isNotNull()
                    .extracting(Scan::getFilename).isEqualTo("a.jpg");
            assertThat(idCache.get(secondId, Scan.class)).isNotNull()
                    .extracting(Scan::getFilename).isEqualTo("committed.jpg");
        } finally {
            reader.shutdownNow();
        }
    }

    private void updateFilename(int id, String name) {
        var patch = new Scan();
        patch.setId(id);
        patch.setFilename(name);
        assertThat(scanService.update(patch).getFilename()).isEqualTo(name);
    }

    private String readFilename(ExecutorService reader, int id) {
        try {
            return reader.submit(() -> scanService.findById(id).getFilename()).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new AssertionError(failure);
        }
    }

    @Test
    void statisticsImportEvictsAfterCommitAndDryRunPreservesCache() throws IOException {
        seedTwoLookups();
        var file = csv("""
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                10000001,C01,U01,2026-01-02,合成类型,12,20000001,合成样本,,,
                """);
        assertThat(statisticsImport.importStatistics(file, true).canImport()).isTrue();
        assertThat(lookupCache().get("1:1")).isNotNull();
        assertThat(statisticsImport.importStatistics(file, false).insertedRows()).isEqualTo(1);
        assertThat(lookupCache().get("1:1")).isNull();
        assertThat(jdbcTemplate.queryForObject("select count(*) from app.mr_statistics", Long.class)).isEqualTo(1);
        assertThat(scanService.getImageLookupByBAH("1", "1").resultCount()).isEqualTo(1);
        assertThat(lookupCache().get("1:1")).isNotNull();
        assertThat(statisticsImport.importStatistics(file, false).changedRows()).isZero();
        assertThat(lookupCache().get("1:1")).isNotNull();
    }

    @Test
    void boxImportEvictsOnlyAfterCommit() throws IOException {
        seedTwoLookups();
        var file = csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                10000001,20000001,A,A,NORMAL,
                """);
        assertThat(boxImport.importArchiveBoxes(file, true).canImport()).isTrue();
        assertThat(lookupCache().get("1:1")).isNotNull();
        assertThat(boxImport.importArchiveBoxes(file, false).insertedRows()).isEqualTo(1);
        assertThat(lookupCache().get("1:1")).isNull();
        assertThat(jdbcTemplate.queryForObject("select count(*) from app.mr_archive_box_record", Long.class))
                .isEqualTo(1);
    }

    @Test
    void boxWriteEvictsOnCommitAndKeepsWarmCacheOnRollback() {
        seedTwoLookups();
        var request = new ArchiveBoxRecordRequest();
        request.setBah("10000001");
        request.setSjh("20000001");
        request.setBoxNo("A");
        request.setStatus("NORMAL");
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertThat(boxRecords.create(request).getId()).isPositive();
            assertThat(lookupCache().get("1:1")).isNotNull();
            status.setRollbackOnly();
        });
        assertThat(lookupCache().get("1:1")).isNotNull();
        assertThat(jdbcTemplate.queryForObject("select count(*) from app.mr_archive_box_record", Long.class))
                .isZero();
        var box = boxRecords.create(request);
        assertThat(box.getId()).isPositive();
        assertThat(lookupCache().get("1:1")).isNull();
    }

    @Test
    void deleteRequiresTheListedVersionEvenForRemarkOnlyChanges() {
        var input = new ArchiveBoxRecordRequest();
        input.setBah("732196");
        input.setBoxNo("BOX-A");
        input.setStatus("NORMAL");
        var created = boxRecords.create(input);
        var id = created.getId();
        var listed = boxRecords.getRecordPage(1, 10, null, null, null, null, null, null, null)
                .getList().getFirst();
        assertThat(listed.getEditVersion()).matches("[0-9a-f]{64}").isEqualTo(created.getEditVersion());
        input.setRemark("synthetic change");
        var edited = boxRecords.update(id, input);
        assertThat(edited.getEditVersion()).isNotEqualTo(listed.getEditVersion());
        for (String stale : new String[] {null, "", listed.getEditVersion()}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> boxRecords.delete(id, stale))
                    .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                            error -> assertThat(error.getCode()).isEqualTo(409));
            assertThat(boxRecords.findById(id).getRemark()).isEqualTo("synthetic change");
        }
        seedTwoLookups();
        assertThat(boxRecords.delete(id, edited.getEditVersion())).isTrue();
        assertThat(lookupCache().get("1:1")).isNull();
        assertThat(boxRecords.findById(id)).isNull();
        assertThat(boxRecords.delete(id, edited.getEditVersion())).isFalse();
    }

    @Test
    void importWaitsForMigrationAndRejectsTheNewlyProtectedSize() throws Exception {
        seedTwoLookups();
        String csv = """
                sjh,bah,brxh,folder,filename,btype,filesize
                00000001,1,B1,F1,a.jpg,0,99
                00000002,2,B2,F2,b.jpg,0,77
                """;
        assertThat(importScans(true, csv).updatedRows()).isEqualTo(2);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var pending = new TransactionTemplate(transactions).execute(status -> {
                assertThat(jdbcTemplate.update("""
                        update mr_scan set migration_status='migrated', file_size=11, migrated_at=now()
                        where folder='F1' and filename='a.jpg'
                        """)).isOne();
                var submitted = worker.submit(() -> importScans(false, csv));
                // 先确认第二个连接确实在等本事务，再放行迁移提交。
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (System.nanoTime() < deadline && !submitted.isDone()) {
                    if (Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                            select exists(select from pg_locks where not granted
                              and pg_backend_pid()=any(pg_blocking_pids(pid)))
                            """, Boolean.class))) return submitted;
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                }
                throw new AssertionError("导入没有等待迁移事务");
            });
            var result = pending.get(10, TimeUnit.SECONDS);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("field").containsExactly("filesize");
        }
        assertThat(jdbcTemplate.queryForList("select file_size from mr_scan order by filename", Long.class))
                .containsExactly(11L, 20L);
        assertThat(lookupCache().get("1:1")).isNotNull();
    }

    private void seedTwoLookups() {
        assertThat(importScans(false, """
                sjh,bah,brxh,folder,filename,btype,filesize
                00000001,1,B1,F1,a.jpg,0,10
                00000002,2,B2,F2,b.jpg,0,20
                """).insertedRows()).isEqualTo(2);
        assertThat(scanService.getImageLookupByBAH("1", "1").resultCount()).isEqualTo(1);
        assertThat(lookupCache().get("1:1")).isNotNull();
    }

    private MockMultipartFile csv(String content) {
        return new MockMultipartFile("file", "synthetic.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    private Cache lookupCache() {
        Cache cache = cacheManager.getCache("scanLookupByBah");
        assertThat(cache).as("CacheConfig 应注册 scanLookupByBah 缓存").isNotNull();
        return cache;
    }

    private DataExchangeImportResult importScans(boolean dryRun, String content) {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "scans.csv",
                "text/csv",
                content.getBytes(StandardCharsets.UTF_8)
        );
        try {
            return scanDataExchangeService.importScans(file, dryRun);
        } catch (IOException e) {
            throw new AssertionError("读取导入文件失败", e);
        }
    }
}
