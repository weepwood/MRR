package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@Import({ScanServiceImpl.class, CacheConfig.class, LargeArchiveScanCachePostgresqlIT.ScanQueryCounter.class})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
class LargeArchiveScanCachePostgresqlIT extends PostgresqlIntegrationTestSupport {

    private static final int ROWS_PER_ARCHIVE = 8_000;
    private static final int CLIENTS = 8;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ScanService scans;
    @Autowired private CacheManager caches;
    @Autowired private ScanQueryCounter queryCounter;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoBean private ImageTypeService imageTypes;
    @MockitoBean private MedicalAccess medicalAccess;

    @Test
    void concurrentLargeArchiveLookupsLoadOncePerKeyAndRefreshAfterInvalidation() throws Exception {
        Cache cache = caches.getCache(CacheConfig.SCAN_LOOKUP_BY_CODE);
        assertThat(cache).isNotNull();
        List<Long> archiveIds = new ArrayList<>();
        try {
            String firstCode = "73100001";
            String secondCode = "73100002";
            ArchiveFixture first = insertArchive(firstCode, "07100001", archiveIds);
            ArchiveFixture second = insertArchive(secondCode, "07100002", archiveIds);
            List<ArchiveFixture> fixtures = List.of(first, second);
            cache.clear();
            int before = queryCounter.count.get();

            runWave("cold", fixtures, 1, "original.jpg");
            assertThat(queryCounter.count.get() - before).isEqualTo(2);

            runWave("warm", fixtures, 4, "original.jpg");
            assertThat(queryCounter.count.get() - before).isEqualTo(2);

            assertThat(jdbc.update("UPDATE app.mr_scan SET filename='updated.jpg' WHERE archive_id=? AND pages=1",
                    first.id())).isEqualTo(1);
            assertThat(lookup(first).scans().getFirst().getFilename()).isEqualTo("original.jpg");
            TransactionTemplate readOnly = new TransactionTemplate(transactions);
            readOnly.setReadOnly(true);
            readOnly.executeWithoutResult(status ->
                    assertThat(lookup(first).scans().getFirst().getFilename()).isEqualTo("updated.jpg"));
            assertThat(queryCounter.count.get() - before).isEqualTo(3);
            assertThat(lookup(first).scans().getFirst().getFilename()).isEqualTo("original.jpg");
            cache.clear();
            runWave("refill", fixtures, 1, "updated.jpg");
            assertThat(queryCounter.count.get() - before).isEqualTo(5);
        } finally {
            cache.clear();
            for (long id : archiveIds) {
                jdbc.update("DELETE FROM app.mr_scan WHERE archive_id=?", id);
                jdbc.update("DELETE FROM app.mr_archive WHERE id=?", id);
            }
        }
    }

    private ArchiveFixture insertArchive(String bah, String sjh, List<Long> archiveIds) {
        Long id = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES (?,?) RETURNING id",
                Long.class, bah, sjh);
        archiveIds.add(id);
        assertThat(jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,sjh,pages,uploadflag,filename)
                SELECT ?,?,?,n,1,'original.jpg' FROM generate_series(1,?) AS n
                """, id, bah, sjh, ROWS_PER_ARCHIVE)).isEqualTo(ROWS_PER_ARCHIVE);
        return new ArchiveFixture(id, bah, sjh);
    }

    private void runWave(String phase, List<ArchiveFixture> fixtures, int requestsPerClient, String firstFilename)
            throws Exception {
        CyclicBarrier start = new CyclicBarrier(CLIENTS);
        List<Future<List<Long>>> clients = new ArrayList<>();
        List<Long> timings = new ArrayList<>();
        try (var workers = Executors.newFixedThreadPool(CLIENTS)) {
            for (int client = 0; client < CLIENTS; client++) {
                int fixtureIndex = client % fixtures.size();
                clients.add(workers.submit(() -> {
                    start.await(15, TimeUnit.SECONDS);
                    List<Long> elapsed = new ArrayList<>();
                    ArchiveFixture fixture = fixtures.get(fixtureIndex);
                    for (int i = 0; i < requestsPerClient; i++) {
                        long started = System.nanoTime();
                        ArchiveLookupResult result = lookup(fixture);
                        elapsed.add(System.nanoTime() - started);
                        assertThat(result.strategy()).isEqualTo(ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT);
                        assertThat(result.archiveId()).isEqualTo(fixture.id());
                        assertThat(result.scans()).hasSize(ROWS_PER_ARCHIVE).allSatisfy(scan ->
                                assertThat(scan.getArchiveId()).isEqualTo(fixture.id()));
                        assertThat(result.scans()).extracting(Scan::getPages)
                                .containsExactlyElementsOf(IntStream.rangeClosed(1, ROWS_PER_ARCHIVE).boxed().toList());
                        Scan first = result.scans().getFirst();
                        assertThat(first.getFilename()).isEqualTo(fixtureIndex == 0 ? firstFilename : "original.jpg");
                        first.setFilename("caller-mutation.jpg");
                    }
                    return elapsed;
                }));
            }
            for (Future<List<Long>> client : clients) {
                timings.addAll(client.get(30, TimeUnit.SECONDS));
            }
        }
        timings.sort(Long::compareTo);
        long p95 = timings.get((int) Math.ceil(timings.size() * 0.95) - 1);
        System.out.printf(java.util.Locale.ROOT,
                "SYNTHETIC_LARGE_ARCHIVE_CACHE phase=%s requests=%d clients=%d scans_per_archive=%d p95_ms=%.3f%n",
                phase, timings.size(), CLIENTS, ROWS_PER_ARCHIVE, p95 / 1_000_000.0);
    }

    private ArchiveLookupResult lookup(ArchiveFixture fixture) {
        return scans.getImageLookupByCode(fixture.bah(), fixture.bah(), fixture.sjh(), fixture.sjh().substring(1));
    }

    private record ArchiveFixture(Long id, String bah, String sjh) {}

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class ScanQueryCounter implements Interceptor {
        private final AtomicInteger count = new AtomicInteger();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            MappedStatement statement = (MappedStatement) invocation.getArgs()[0];
            if (statement.getId().equals(ScanMapper.class.getName() + ".findActiveByArchiveId")) {
                count.incrementAndGet();
            }
            return invocation.proceed();
        }
    }
}
