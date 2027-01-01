package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.BackendRestartGate;
import com.weepwood.imgapi.service.*;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Opt-in paired observations only. No external URL, data set, index or acceptance threshold. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DatabaseCheckCapacityExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    private static final int REQUESTS = 1200;
    private static final long MIN_FREE = 2L << 30; // Protect the local lab, not a site budget.
    private DatabaseCheckService checks;
    private ExecutorService worker;
    private Path data;

    @Test
    void comparePairedArchiveReadsWithAndWithoutOneFullCheck() throws Exception {
        assertThat(System.getenv("MRR_CHECK_LOAD_LAB")).isEqualTo("synthetic");
        String directory = jdbc.queryForObject("show data_directory", String.class);
        assertThat(SyntheticPostgresLab.matches(directory)).isTrue();
        data = Path.of(directory);
        assertThat(Files.getFileStore(data).getUsableSpace()).isGreaterThan(MIN_FREE);
        assertThat(jdbc.queryForObject("show log_min_duration_statement", String.class)).isEqualTo("100ms");
        assertThat(jdbc.queryForObject("select count(*) from pg_stat_replication", Long.class)).isZero();
        // Prove that a missing logger cannot be reported as zero slow statements.
        Path log = data.getParent().resolve("postgres.log");
        long offset = Files.size(log);
        jdbc.execute("select pg_sleep(0.12) /* T12 calibration */");
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3))
                .until(() -> slowStatements(log, offset) > 0);
        assertThat(jdbc.queryForObject("select count(*) from app.mr_scan", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from app.mr_archive", Long.class)).isZero();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            jdbc.execute("set local session_replication_role=replica");
            jdbc.update("""
                    insert into app.mr_archive(id,bah,sjh)
                    select i,(19100000+i)::text,(810000+i)::text from generate_series(1,2000) i
                    """);
            jdbc.update("""
                    insert into app.mr_scan(bah,sjh,archive_id,pages,uploadflag,filename)
                    select a.bah,a.sjh,a.id,i,case when i<58 then 1 when i<60 then 0 end,'synthetic.jpg'
                    from app.mr_archive a cross join generate_series(1,60) i
                    """);
        });
        jdbc.execute("vacuum analyze app.mr_archive");
        jdbc.execute("vacuum analyze app.mr_scan");
        var query = new DatabaseCheckQuery(jdbc, transactions, new CensusExecutionGate(jdbc, 0));
        try (var executor = Executors.newSingleThreadExecutor()) {
            worker = executor;
            checks = new DatabaseCheckService(query, worker, mock(DeploymentReadinessService.class),
                    mock(MaintenanceModeService.class), new BackendRestartGate(), 60, true);
            runPairs();
        }
    }

    private void runPairs() throws Exception {
        System.out.printf("T12 archives=2000 scans=120000 pg=%s bytes=%d replicationLag=NA (no replica)%n",
                jdbc.queryForObject("show server_version_num", String.class),
                jdbc.queryForObject("select pg_database_size(current_database())", Long.class));
        for (int i = 0; i < 100; i++) {
            read(i, false);
            read(i, true);
        }
        fullCheck();
        var a1 = measure("A1");
        var b1 = measure("B1");
        var b2 = measure("B2");
        var a2 = measure("A2");
        compare("1", a1, b1);
        compare("2", a2, b2);
    }

    private long fullCheck() throws Exception {
        long started = System.nanoTime();
        var submitted = checks.start();
        // The observation must not hold start()'s monitor for the duration of the query.
        // One queue, one worker. Read the final snapshot immediately after the check exits.
        var result = worker.submit(checks::latest).get(65, TimeUnit.SECONDS);
        assertThat(result.id()).isEqualTo(submitted.id());
        long elapsed = System.nanoTime() - started;
        assertThat(result.status()).as(result.message()).isEqualTo("SUCCESS");
        assertThat(result.findings()).anyMatch(row -> row.source().equals("扫描") &&
                row.item().equals("总行数") && row.count() == 120000);
        return elapsed;
    }

    private void read(int i, boolean scan) {
        int id = 1 + (i * 137) % 2000;
        if (scan) {
            var page = jdbc.queryForList("""
                    select id from app.mr_scan where archive_id=? and uploadflag=1
                    order by pages,id limit 20
                    """, Long.class, id);
            if (page.size() != 20) throw new IllegalStateException("Incomplete page");
        } else {
            String bah = jdbc.queryForObject("select bah from app.mr_archive where id=?", String.class, id);
            if (!String.valueOf(19100000 + id).equals(bah)) throw new IllegalStateException("Unexpected archive");
        }
    }

    private record Lane(long[] nanos, BitSet during) {}
    private record Round(Lane archive, Lane scans) {
        long[] pairedWith(Round busy) {
            return LongStream.concat(
                    busy.archive.during.stream().mapToLong(i -> archive.nanos[i]),
                    busy.scans.during.stream().mapToLong(i -> scans.nanos[i])
            ).sorted().toArray();
        }
    }

    // Compare the same lane and request ordinal. A whole-round percentile can hide a brief spike.
    private static void compare(String pair, Round baseline, Round busy) {
        long[] a = baseline.pairedWith(busy), b = busy.pairedWith(busy);
        assertThat(busy.archive.during.cardinality()).isPositive();
        assertThat(busy.scans.during.cardinality()).isPositive();
        System.out.printf(Locale.ROOT, "T12 matched%s n=%d A95=%.3f B95=%.3f A99=%.3f B99=%.3f%n",
                pair, b.length, percentile(a,95), percentile(b,95), percentile(a,99), percentile(b,99));
    }

    private Lane workload(CountDownLatch start, boolean scan) throws Exception {
        start.await();
        long[] nanos = new long[REQUESTS];
        var during = new BitSet(REQUESTS);
        for (int i = 0; i < REQUESTS; i++) {
            if ("RUNNING".equals(checks.drainState())) during.set(i);
            long begin = System.nanoTime();
            read(i, scan);
            nanos[i] = System.nanoTime() - begin;
            if (nanos[i] > 2_000_000_000L) throw new IllegalStateException("Lab safety stop: stalled read");
            Thread.sleep(3);
        }
        return new Lane(nanos, during);
    }

    private record Stats(long bytes, long files, long deadlocks, String reset) {}
    private Stats stats() {
        return jdbc.queryForObject("""
                select temp_bytes,temp_files,deadlocks,coalesce(stats_reset::text,'initial')
                from pg_stat_database where datname=current_database()
                """, (rs, n) -> new Stats(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4)));
    }

    private Round measure(String label) throws Exception {
        boolean concurrent = label.startsWith("B");
        Thread.sleep(1200); // let the previous round's cumulative statistics flush
        var before = stats();
        Path log = data.getParent().resolve("postgres.log");
        long offset = Files.size(log);
        var start = new CountDownLatch(1);
        int samples = 0, waits = 0, overlap = 0;
        long minFree = Long.MAX_VALUE;
        try (var pool = Executors.newFixedThreadPool(3)) {
            var archive = pool.submit(() -> workload(start, false));
            var scans = pool.submit(() -> workload(start, true));
            var check = pool.submit(() -> {
                start.await();
                if (!concurrent) return 0L;
                Thread.sleep(100);
                return fullCheck();
            });
            long begin = System.nanoTime();
            start.countDown();
            try {
                while (!archive.isDone() || !scans.isDone() || !check.isDone()) {
                    if (archive.isDone()) archive.get();
                    if (scans.isDone()) scans.get();
                    if (check.isDone()) check.get();
                    if (!archive.isDone() && !scans.isDone() && checks.drainState().equals("RUNNING")) overlap++;
                    boolean blocked = Boolean.TRUE.equals(jdbc.queryForObject("""
                            select exists(select from pg_stat_activity where datname=current_database()
                                and wait_event_type='Lock') or exists(select from pg_locks where not granted
                                and database=(select oid from pg_database where datname=current_database()))
                            """, Boolean.class));
                    samples++;
                    if (blocked) waits++;
                    minFree = Math.min(minFree, Files.getFileStore(data).getUsableSpace());
                    if (minFree < MIN_FREE || waits > 0 || System.nanoTime()-begin > 30_000_000_000L)
                        throw new IllegalStateException("Incomplete round: space, lock or duration guard");
                    Thread.sleep(25);
                }
                var result = new Round(archive.get(), scans.get());
                double seconds = (System.nanoTime()-begin) / 1e9;
                long duration = check.get();
                assertThat(overlap > 0).isEqualTo(concurrent);
                assertThat(samples).isPositive();
                Thread.sleep(1200);
                var after = stats();
                assertThat(after.reset).isEqualTo(before.reset);
                assertThat(after.bytes).isGreaterThanOrEqualTo(before.bytes);
                assertThat(after.files).isGreaterThanOrEqualTo(before.files);
                assertThat(after.deadlocks).isEqualTo(before.deadlocks);
                long slow = slowStatements(log, offset);
                long[] all = LongStream.concat(Arrays.stream(result.archive.nanos), Arrays.stream(result.scans.nanos)).sorted().toArray();
                System.out.printf(Locale.ROOT, "T12 %s n=%d seconds=%.3f rps=%.1f p50=%.3f p95=%.3f p99=%.3f max=%.3f "
                        + "reads100ms=%d pg100ms=%d samples=%d waits=%d overlap=%d deadlocks=%d tempFiles=%d "
                        + "tempBytes=%d minFree=%d checkMs=%s%n", label, all.length, seconds, all.length / seconds,
                        percentile(all,50),percentile(all,95),percentile(all,99),percentile(all,100),
                        Arrays.stream(all).filter(x -> x >= 100_000_000L).count(), slow, samples, waits, overlap,
                        after.deadlocks-before.deadlocks, after.files-before.files, after.bytes-before.bytes, minFree,
                        concurrent ? String.format(Locale.ROOT,"%.3f",duration / 1e6) : "NA");
                return result;
            } finally {
                pool.shutdownNow();
                var last = checks.latest();
                if (last.completedAt() == null && last.id() != null) {
                    try { checks.cancel(last.id()); }
                    catch (com.weepwood.imgapi.exception.BusinessException e) {
                        if (!"IDLE".equals(checks.drainState())) throw e;
                    }
                }
            }
        }
    }

    private static long slowStatements(Path log, long offset) throws java.io.IOException {
        try (var in = Files.newInputStream(log)) {
            in.skipNBytes(offset);
            String entries = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return entries.lines().filter(s -> s.startsWith("T12|imgapi|") && s.contains("duration:")).count();
        }
    }

    private static double percentile(long[] sorted, int percent) {
        return sorted[(int)Math.ceil(sorted.length * percent / 100d) - 1] / 1e6;
    }
}
