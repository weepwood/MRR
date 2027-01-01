package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.SystemSettingService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DeploymentReadinessServiceTest {

    private static DeploymentReadinessService readiness(OssService oss) {
        var source = mock(ImageUrlService.class);
        return new DeploymentReadinessService(mock(JdbcTemplate.class), mock(Flyway.class), new ImageProperties(),
                new ArchiveExportProperties(), source, oss, mock(SystemSettingService.class), 0, 48, 1, 1000000);
    }

    @Test
    void localDirectoryOnlySupportsGatewayDelivery(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var service = readiness(mock(OssService.class));
        try {
            var properties = (ImageProperties) ReflectionTestUtils.getField(service, "imageProperties");
            var source = (ImageUrlService) ReflectionTestUtils.getField(service, "imageUrlService");
            properties.setBasePath(root.toString());
            assertEquals("CRITICAL", imageCheck(service).get("severity"));
            when(source.isGatewayDelivery()).thenReturn(true);
            assertEquals(true, imageCheck(service).get("passed"));
            assertTrue(!imageCheck(service).toString().contains(root.toString()));
            for (String path : new String[]{"", root.resolve("missing").toString(),
                    Files.createFile(root.resolve("file")).toString()}) {
                properties.setBasePath(path);
                var check = imageCheck(service);
                assertEquals("CRITICAL", check.get("severity"));
                assertEquals(false, check.get("passed"));
            }
        } finally {
            service.shutdown();
        }
    }

    private static Map<?, ?> imageCheck(DeploymentReadinessService service) {
        return ReflectionTestUtils.invokeMethod(service, "checkNginxSources", "local");
    }

    @Test
    void nginxProbeDeduplicatesNodesAndOnlyBlocksWhenLocalDeliveryDependsOnThem() throws Exception {
        var service = readiness(mock(OssService.class));
        var properties = (ImageProperties) ReflectionTestUtils.getField(service, "imageProperties");
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var probes = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                probes.incrementAndGet();
                exchange.sendResponseHeaders(exchange.getRequestURI().getPath().startsWith("/up") ? 403 : 503, -1);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            properties.setServerUrlDefault(base + "/up");
            properties.setServerUrlBa01(" " + base + "/up ");
            var all = imageCheck(service);
            assertEquals(true, all.get("passed"));
            assertEquals("ALL_AVAILABLE", ((Map<?, ?>) all.get("details")).get("state"));
            assertEquals(1, probes.get());

            properties.setServerUrlBa02(base + "/down/");
            var partial = imageCheck(service);
            assertEquals(false, partial.get("passed"));
            assertEquals("WARNING", partial.get("severity"));
            var details = (Map<?, ?>) partial.get("details");
            assertEquals(2, details.get("configured"));
            assertEquals(1, details.get("reachable"));
            assertEquals("PARTIAL", details.get("state"));
            Map<?, ?> fallback = ReflectionTestUtils.invokeMethod(service, "checkNginxSources", "oss");
            assertEquals(true, fallback.get("passed"));

            properties.setServerUrlDefault(null);
            properties.setServerUrlBa01(null);
            var down = imageCheck(service);
            assertEquals("ALL_UNAVAILABLE", ((Map<?, ?>) down.get("details")).get("state"));
            assertEquals("CRITICAL", down.get("severity"));
            assertEquals(false, down.get("passed"));
            properties.setServerUrlBa02("invalid URI");
            assertEquals(0, ((Map<?, ?>) imageCheck(service).get("details")).get("reachable"));
        } finally {
            server.stop(0);
            service.shutdown();
        }
    }

    @Test
    void saturatedProbeKeepsSourceSeverityAndSkipsStorage() {
        for (String preferred : new String[]{"oss", "nas"}) {
            var oss = mock(OssService.class);
            var service = readiness(oss);
            var gate = new CountDownLatch(1);
            try {
                var pool = (ThreadPoolExecutor) ReflectionTestUtils.getField(service, "ossHealthExecutor");
                pool.submit(() -> {
                    gate.await();
                    return true;
                });
                pool.submit(() -> true);
                var result = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss", preferred);
                assertEquals(false, result.get("passed"));
                assertEquals("oss".equals(preferred) ? "CRITICAL" : "WARNING", result.get("severity"));
                assertEquals("检查失败（RejectedExecutionException）", result.get("message"));
                verifyNoInteractions(oss);
            } finally {
                gate.countDown();
                service.shutdown();
            }
        }
    }

    @Test
    void stalledProbeCannotAccumulateCancelledTasksAndRecovers() throws Exception {
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var oss = mock(OssService.class);
        var healthy = new com.weepwood.imgapi.dto.resp.OssBrowserPageDTO();
        healthy.setConfigured(true);
        when(oss.browseObjects("medical-records/", null, 1)).thenAnswer(call -> {
            entered.countDown();
            // Simulate an SDK call which does not return on interrupt.
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) { /* wait for explicit release */ }
            }
            return healthy;
        });
        var service = readiness(oss);
        try {
            var first = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss", "oss");
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertEquals(false, first.get("passed"));
            assertEquals("CRITICAL", first.get("severity"));
            var retry = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss", "oss");
            assertEquals(false, retry.get("passed"));
            var pool = (ThreadPoolExecutor) ReflectionTestUtils.getField(service, "ossHealthExecutor");
            assertTrue(pool.getQueue().isEmpty());
            release.countDown();
            assertEquals(true, ((Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss", "oss")).get("passed"));
        } finally {
            release.countDown();
            service.shutdown();
        }
    }

    @Test
    void interruptedProbePreservesCallerInterrupt() {
        var oss = mock(OssService.class);
        var service = readiness(oss);
        var release = new CountDownLatch(1);
        when(oss.browseObjects("medical-records/", null, 1)).thenAnswer(call -> { release.await(); return null; });
        try {
            Thread.currentThread().interrupt();
            var result = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss", "oss");
            assertTrue(Thread.interrupted());
            assertEquals(false, result.get("passed"));
        } finally {
            Thread.interrupted();
            release.countDown();
            service.shutdown();
        }
    }

    @Test
    void databaseExceptionTextIsNotExposedInReadiness() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        org.mockito.Mockito.when(jdbc.queryForObject("SELECT 1", Integer.class))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("SYNTHETIC private patient and jdbc location"));
        var service = new DeploymentReadinessService(jdbc, mock(Flyway.class), new ImageProperties(),
                new ArchiveExportProperties(), mock(ImageUrlService.class), mock(OssService.class),
                mock(SystemSettingService.class), 0L, 48L, 1L, 1000000L);
        try {
            var result = (Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "checkDatabase");
            org.assertj.core.api.Assertions.assertThat(result.toString()).doesNotContain("SYNTHETIC private");
            org.assertj.core.api.Assertions.assertThat(result.get("passed")).isEqualTo(false);
        } finally { service.shutdown(); }
    }

    @Test
    void readingSnapshotDoesNotPerformDatabaseOrNetworkChecks() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        Flyway flyway = mock(Flyway.class);
        ImageProperties imageProperties = mock(ImageProperties.class);
        ArchiveExportProperties exportProperties = mock(ArchiveExportProperties.class);
        ImageUrlService imageUrlService = mock(ImageUrlService.class);
        OssService ossService = mock(OssService.class);
        SystemSettingService systemSettingService = mock(SystemSettingService.class);

        DeploymentReadinessService service = new DeploymentReadinessService(
                jdbcTemplate,
                flyway,
                imageProperties,
                exportProperties,
                imageUrlService,
                ossService,
                systemSettingService,
                0L,
                48L,
                1L,
                1_000_000L
        );

        try {
            Map<String, Object> snapshot = service.getSnapshot();

            assertTrue(service.isReadOnly());
            assertEquals("READ_ONLY_DEGRADED", snapshot.get("mode"));
            assertEquals(Instant.EPOCH.toString(), snapshot.get("checkedAt"));
            verifyNoInteractions(
                    jdbcTemplate,
                    flyway,
                    imageProperties,
                    exportProperties,
                    imageUrlService,
                    ossService,
                    systemSettingService
            );
        } finally {
            service.shutdown();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {-60, 173000})
    void futureOrSlightlyOverdueBackupIsNotHealthy(long ageSeconds) {
        var service = readiness(mock(OssService.class));
        try {
            var settings = (SystemSettingService) ReflectionTestUtils.getField(service, "systemSettingService");
            when(settings.getSetting("lastSuccessfulBackupAt"))
                    .thenReturn(Instant.now().minusSeconds(ageSeconds).toString(), Instant.now().minusSeconds(60).toString());
            var result = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkBackupAge");
            assertEquals(false, result.get("passed"));
            assertEquals("WARNING", result.get("severity"));
            var recovered = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkBackupAge");
            assertEquals(true, recovered.get("passed"));
        } finally {
            service.shutdown();
        }
    }

    @Test
    void freeSpaceThresholdBlocksAndRecoversWithoutFillingDisk(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        var config = new ArchiveExportProperties();
        config.setTempDirectory(root.toString());
        for (long threshold : new long[]{Long.MAX_VALUE, 0}) {
            var service = new DeploymentReadinessService(mock(JdbcTemplate.class), mock(Flyway.class),
                    new ImageProperties(), config, mock(ImageUrlService.class), mock(OssService.class),
                    mock(SystemSettingService.class), threshold, 48, 1, 1000000);
            try {
                var result = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkTemporaryDirectory");
                assertEquals(threshold == 0, result.get("passed"));
                assertEquals("CRITICAL", result.get("severity"));
            } finally {
                service.shutdown();
            }
        }
    }
}
