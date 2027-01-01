package com.weepwood.imgapi.integration.service;

import com.zaxxer.hikari.HikariDataSource;
import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.dto.req.StatisticsBatchRequest;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.mapper.StatisticsMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.DataExchangeExportService;
import com.weepwood.imgapi.service.PatientAnalyticsService;
import com.weepwood.imgapi.service.PatientImportService;
import com.weepwood.imgapi.service.StatisticsService;
import com.weepwood.imgapi.service.impl.StatisticsServiceImpl;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.flywaydb.core.Flyway;
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in only, disposable native PostgreSQL 16 lab. No time-based pass/fail thresholds. */
@EnabledIfEnvironmentVariable(named = "MRR_QUERY_THROUGHPUT_LAB", matches = "synthetic")
@MybatisTest
@TestPropertySource(properties = {"mybatis.mapper-locations=classpath*:mapper/*.xml", "spring.flyway.target=20261211120000"})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({StatisticsServiceImpl.class, PatientAnalyticsService.class, DataExchangeExportService.class,
        PatientImportService.class, TabularImportFileReader.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class QueryThroughputExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired StatisticsService statistics;
    @Autowired StatisticsMapper stats;
    @Autowired SearchMapper patients;
    @Autowired ArchiveBoxRecordMapper boxes;
    @Autowired ScanMapper scans;
    @Autowired PatientAnalyticsService analytics;
    @Autowired DataExchangeExportService exports;
    @Autowired PatientImportService imports;
    @Autowired TabularImportFileReader reader;
    @MockitoBean MedicalAccess access;

    private static final int N = 120000;
    private String profile;
    private final Map<String, Object> references = new HashMap<>();

    @Test void syntheticQueries() throws Exception {
        assertThat(System.getenv("MRR_TEST_POSTGRES_URL")).startsWith("jdbc:postgresql://127.0.0.1:");
        for (String table : List.of("mr_statistics", "mr_patient", "mr_archive_box_record", "mr_scan")) {
            assertThat(db.queryForObject("select count(*) from app." + table, Long.class)).isZero();
        }
        var main = db.getDataSource().unwrap(HikariDataSource.class);
        assertThat(main.getJdbcUrl()).startsWith(System.getenv("MRR_TEST_POSTGRES_URL"));
        assertThat(main.getDataSourceProperties().get("reWriteBatchedInserts")).hasToString("true");
        seed();
        // Existing installations build the indexes *after* loading their histories.
        // Retain the old physical order and include both forward migrations in the experiment.
        var upgrade = Flyway.configure().dataSource(main).schemas("app").defaultSchema("app");
        upgrade.getConfigurationExtension(PostgreSQLConfigurationExtension.class).setTransactionalLock(false);
        var flyway = upgrade.load();
        long start = System.nanoTime();
        assertThat(flyway.migrate().migrationsExecuted).isGreaterThanOrEqualTo(2);
        System.out.printf(Locale.ROOT, "MRR_UPGRADE %.2f%n", (System.nanoTime() - start) / 1e6);
        db.execute("analyze app.mr_statistics, app.mr_patient, app.mr_archive_box_record");
        for (var name : List.of("idx_stats_calendar_page", "idx_box_updated_cursor", "idx_patient_missing_date")) {
            System.out.printf(Locale.ROOT, "MRR_SIZE %s %d%n", name,
                    db.queryForObject("select pg_relation_size(?::regclass)", Long.class, "app." + name));
        }
        run("base");
        indexes("build-linked-query-indexes.sql");
        run("linked");
        indexes("build-selective-search-indexes.sql");
        indexes("build-patient-missing-day-index.sql");
        run("selective");
        concurrentLookups();
        compareBatches(main);
        largeExport();
        verifyCommitAndReplay();
    }

    private void seed() {
        db.execute("""
                insert into app.mr_statistics(bah,sjh,date,type,pages,patientname,patientid,inpatientdepartment)
                select lpad((i+100000)::text,8,'0'),(80000000+i)::text,
                       case when i%%257=0 then 'invalid' when i%%7=0 then to_char(current_date-i%%1461,'YYYY/MM/DD')
                            else to_char(current_date-i%%1461,'YYYY-MM-DD') end,
                       'type'||(i%%4),i%%80+1,'Synthetic'||i,'PID'||i,'Unit'||(i%%36)
                from generate_series(1, %d) i
                """.formatted(N));
        db.execute("""
                insert into app.mr_archive_box_record(bah,sjh,box_no,updated_at)
                select case when id%9<>0 then bah end,sjh,'BOX'||(id/80),timestamp '2026-01-01'
                from app.mr_statistics order by id
                """);
        db.execute("""
                insert into app.mr_patient(bah,sjh,idcard,name,ruyuan,department)
                select bah,sjh,case when id%101<>0 then 'synthetic'||(id/2) end,patientname,
                       current_date-id%1461,inpatientdepartment
                from app.mr_statistics order by id
                """);
        db.execute("""
                insert into app.mr_scan(bah,sjh,pages,filename,folder,uploadflag)
                select bah,sjh,p,'scan'||id||'_'||p||'.jpg','SYN'||id,1
                from app.mr_statistics cross join generate_series(1,3) p order by id,p
                """);
        for (String table : List.of("mr_statistics", "mr_patient", "mr_archive_box_record", "mr_scan")) {
            db.execute("vacuum analyze app." + table);
        }
    }

    private void indexes(String name) throws Exception {
        String sql = Files.readString(Path.of("scripts", name)).replaceAll("(?m)^\\s*(?:--|\\\\|SET ).*$", "");
        for (String statement : sql.split(";")) {
            if (statement.isBlank()) continue;
            assertThat(statement.stripLeading()).startsWith("CREATE INDEX CONCURRENTLY");
            long start = System.nanoTime();
            db.execute(statement);
            String key = statement.replace("IF NOT EXISTS ", "").strip().split("\\s+")[3];
            Long bytes = db.queryForObject("select pg_relation_size(?::regclass)", Long.class, "app." + key);
            System.out.printf(Locale.ROOT, "MRR_INDEX %s %d %.2f%n", key, bytes, (System.nanoTime()-start)/1e6);
        }
        db.execute("analyze app.mr_statistics, app.mr_patient, app.mr_archive_box_record, app.mr_scan");
    }

    private void measure(String key, Callable<?> call) throws Exception {
        Object expected = call.call();
        references.putIfAbsent(key, expected);
        assertThat(expected).as(key).isEqualTo(references.get(key));
        long[] ns = new long[5];
        for (int i = 0; i < ns.length; i++) {
            long start = System.nanoTime();
            Object result = call.call();
            ns[i] = System.nanoTime() - start;
            assertThat(result).isEqualTo(expected);
        }
        System.out.printf(Locale.ROOT, "MRR_PERF %s %s %s%n", profile, key, Arrays.toString(ns));
    }

    private void plan(String key, String query) {
        String sql = "explain (analyze, buffers, timing off) " + query;
        for (String line : db.queryForList(sql, String.class)) {
            System.out.println("MRR_PLAN " + profile + " " + key + " " + line.strip());
        }
    }

    private void run(String label) throws Exception {
        profile = label;
        String day = LocalDate.now().minusDays(7).toString();
        var items = IntStream.rangeClosed(1, 200).mapToObj(i ->
                new StatisticsBatchRequest.Item(null, Integer.toString(80_000_000 + i * 500))).toList();
        var batch = new StatisticsBatchRequest(items, null, null, null, null, null, null, 1, 25, "date", "desc");
        ScanRequest request = new ScanRequest();
        request.setSjh("80119999");
        plan("day", "select * from app.mr_statistics where app.try_parse_date(replace(date,'.','-')) = current_date - 7 "
                + "order by app.try_parse_date(replace(date,'.','-')) desc,bah,id limit 25");
        plan("deep", "select id, app.try_parse_date(replace(date,'.','-')) as day_key, bah "
                + "from app.mr_statistics order by day_key desc,bah,id limit 25 offset 80000");
        plan("scan", "select * from app.mr_scan where sjh like '%80119999%' order by id limit 25");
        plan("missing", "select id from app.mr_patient where nullif(btrim(idcard),'') is null "
                + "order by coalesce(ruyuan,app.try_parse_date(split_part(replace(btrim(admissiontime),'T',' '),' ',1))) "
                + "desc nulls last, id desc limit 25");
        measure("stats_day_page", () ->
                statistics.getPageSnapshot(1, 25, null, null, null, null, day, day, "date", "desc").getTotal());
        measure("stats_day_count", () -> stats.getTotalCountByCondition(null, null, null, null, day, day));
        measure("stats_page", () ->
                stats.findWithConditionAndPagination(0, 25, null, null, null, null, null, null, "date", "desc").size());
        measure("stats_deep", () ->
                stats.findWithConditionAndPagination(80000, 25, null, null, null, null, null, null, "date", "desc").size());
        measure("stats_batch200", () -> statistics.getBatchPage(batch, "date", "desc").getTotal());
        measure("dashboard", () -> statistics.getDashboardSnapshot().toString());
        measure("patient_keyword", () -> patients.findPatientEditPage(0, 25, "Synthetic119999").size());
        measure("patient_summary", () -> analytics.getSummary(LocalDate.now().getYear()));
        measure("patient_missing", () -> analytics.getMissingIdCardPage(1, 25).getTotal());
        measure("patient_groups", () -> analytics.getMultiRecordPage(1, 25, true).getTotal());
        measure("box_bah", () ->
                boxes.findPage(0, 25, null, "00219999", "219999", null, null, null, null, "updatedAt", "desc").size());
        measure("box_shelf", () ->
                boxes.findPage(0, 25, null, null, null, "80119999", "80119999", null, null, "updatedAt", "desc").size());
        measure("box_deep", () ->
                boxes.findPage(80000, 25, null, null, null, null, null, null, null, "updatedAt", "desc").size());
        measure("scan_shelf", () -> scans.findByConditionWithPagination(request, 0, 25).size());
        var byBah = new ScanRequest();
        byBah.setBah("00219999");
        measure("scan_bah", () -> scans.findByConditionWithPagination(byBah, 0, 25).size());
        measure("export_patient_keyword", () -> {
            var csv = new StringWriter();
            exports.exportPatients("Synthetic119999", csv);
            return csv.toString();
        });
        measure("export_box_bah", () -> {
            var csv = new StringWriter();
            exports.exportArchiveBoxes(null, "00219999", null, null, null, csv);
            return csv.toString();
        });
        measure("export_stats_keyword", () -> {
            var csv = new StringWriter();
            exports.exportStatistics("Synthetic119999", null, null, null, null, null, csv);
            return csv.toString();
        });
        var file = syntheticFile();
        assertThat(references).containsEntry("stats_page", 25).containsEntry("stats_deep", 25)
                .containsEntry("stats_batch200", 200L).containsEntry("patient_keyword", 1)
                .containsEntry("scan_shelf", 3).containsEntry("scan_bah", 3).containsEntry("box_bah", 1)
                .containsEntry("box_deep", 25).containsEntry("box_shelf", 1);
        assertThat(references.get("export_patient_keyword").toString()).contains("Synthetic119999");
        assertThat(references.get("export_box_bah").toString()).contains("00219999");
        assertThat(references.get("export_stats_keyword").toString()).contains("Synthetic119999");
        measure("import_check10k", () -> {
            var report = imports.importPatients(file, true);
            assertThat(report.canImport()).isTrue();
            assertThat(report.validRows()).isEqualTo(10000);
            return report.validRows();
        });
    }

    private void concurrentLookups() throws Exception {
        var expected = references.get("stats_day_page");
        var day = LocalDate.now().minusDays(7).toString();
        try (var workers = Executors.newFixedThreadPool(4)) {
            var tasks = IntStream.range(0, 4).mapToObj(worker -> (Callable<long[]>) () -> {
                long[] pairs = new long[25];
                for (int i = 0; i < pairs.length; i++) {
                    long start = System.nanoTime();
                    var page = statistics.getPageSnapshot(1, 25, null, null, null, null, day, day, "date", "desc");
                    var result = boxes.findPage(0, 25, null, "00219999", "219999", null, null, null, null, "updatedAt", "desc");
                    pairs[i] = System.nanoTime() - start;
                    assertThat(page.getTotal()).isEqualTo(expected);
                    assertThat(result).hasSize(1);
                }
                return pairs;
            }).toList();
            var futures = workers.invokeAll(tasks, 60, TimeUnit.SECONDS);
            long[] times = new long[100];
            for (int i = 0; i < futures.size(); i++) {
                System.arraycopy(futures.get(i).get(), 0, times, i * 25, 25);
            }
            System.out.println("MRR_PERF concurrent day_and_box " + Arrays.toString(times));
        }
    }

    private void largeExport() throws Exception {
        Long boundary = db.queryForObject("select id from app.mr_patient order by id offset 99999 limit 1", Long.class);
        var first = new DataExchangeExportService.Volume(100_000, boundary);
        measure("patient_export100k", () -> {
            var pages = new ArrayList<DataExchangeExportService.Volume>();
            exports.exportPatients(null, null, Writer.nullWriter(), pages::add);
            assertThat(pages).containsExactly(first);
            return pages;
        });
        var tail = new ArrayList<DataExchangeExportService.Volume>();
        exports.exportPatients(null, boundary, Writer.nullWriter(), tail::add);
        assertThat(tail).containsExactly(new DataExchangeExportService.Volume(N - 100_000, null));
    }

    private MockMultipartFile syntheticFile() {
        var content = new StringBuilder("bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh\n");
        for (int i = 1; i <= 10_000; i++) {
            content.append(20_000_000 + i).append(",P").append(i).append(",,,,,,,").append(60_000_000 + i).append('\n');
        }
        return new MockMultipartFile("file", "synthetic.csv", "text/csv", content.toString().getBytes(StandardCharsets.UTF_8));
    }

    private HikariDataSource batchPool(HikariDataSource source, boolean rewrite) {
        var pool = new HikariDataSource();
        pool.setJdbcUrl(source.getJdbcUrl());
        pool.setUsername(source.getUsername());
        pool.setPassword(source.getPassword());
        pool.setMaximumPoolSize(1);
        pool.addDataSourceProperty("reWriteBatchedInserts", Boolean.toString(rewrite));
        return pool;
    }

    // Alternate order across identical pools. Include parsing, temporary staging and all checks.
    private void compareBatches(HikariDataSource main) {
        var file = syntheticFile();
        try (var off = batchPool(main, false); var on = batchPool(main, true)) {
            long[][] samples = new long[2][8];
            for (int round = -2; round < samples[0].length; round++) {
                for (int step = 0; step < 2; step++) {
                    int mode = (round + step) & 1;
                    var pool = mode == 0 ? off : on;
                    var service = new PatientImportService(new JdbcTemplate(pool), reader, access);
                    var tx = new TransactionTemplate(new DataSourceTransactionManager(pool));
                    long start = System.nanoTime();
                    var result = tx.execute(status -> {
                        try {
                            return service.importPatients(file, true);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
                    long duration = System.nanoTime() - start;
                    assertThat(result.canImport()).isTrue();
                    assertThat(result.validRows()).isEqualTo(10000);
                    if (round >= 0) samples[mode][round] = duration;
                }
            }
            System.out.println("MRR_PERF disabled import_check10k " + Arrays.toString(samples[0]));
            System.out.println("MRR_PERF enabled import_check10k " + Arrays.toString(samples[1]));
        }
        assertThat(db.queryForObject("select count(*) from app.mr_patient", Integer.class)).isEqualTo(N);
    }

    // Run last, after read measurements. Real commits on the disposable database, never real identities.
    private void verifyCommitAndReplay() throws IOException {
        var file = syntheticFile();
        long start = System.nanoTime();
        var first = imports.importPatients(file, false);
        long commit = System.nanoTime() - start;
        assertThat(first.insertedRows()).isEqualTo(10000);
        start = System.nanoTime();
        var again = imports.importPatients(file, false);
        long replay = System.nanoTime() - start;
        assertThat(again.insertedRows()).isZero();
        assertThat(again.duplicateRows()).isEqualTo(10000);
        assertThat(db.queryForObject("select count(*) from app.mr_patient", Integer.class)).isEqualTo(N + 10000);
        System.out.printf(Locale.ROOT, "MRR_COMMIT insert10k %.2f replay10k %.2f%n", commit / 1e6, replay / 1e6);
    }
}
