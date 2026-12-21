package com.zjcxph.imgapi.unit.service;

import com.zjcxph.imgapi.config.ArchiveExportProperties;
import com.zjcxph.imgapi.config.ImageProperties;
import com.zjcxph.imgapi.service.DeploymentReadinessService;
import com.zjcxph.imgapi.service.ImageUrlService;
import com.zjcxph.imgapi.service.OssService;
import com.zjcxph.imgapi.service.SystemSettingService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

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
        return readiness(oss, "oss");
    }

    private static DeploymentReadinessService readiness(OssService oss, String preferred) {
        var source = mock(ImageUrlService.class);
        when(source.getEffectiveImageSource()).thenReturn(preferred);
        return new DeploymentReadinessService(mock(JdbcTemplate.class), mock(Flyway.class), new ImageProperties(),
                new ArchiveExportProperties(), source, oss, mock(SystemSettingService.class), 0, 48, 1, 1000000);
    }

    @Test
    void saturatedProbeKeepsSourceSeverityAndSkipsStorage() {
        for (String preferred : new String[]{"oss", "nas"}) {
            var oss = mock(OssService.class);
            var service = readiness(oss, preferred);
            var gate = new CountDownLatch(1);
            try {
                var pool = (ThreadPoolExecutor) ReflectionTestUtils.getField(service, "ossHealthExecutor");
                pool.submit(() -> {
                    gate.await();
                    return true;
                });
                pool.submit(() -> true);
                var result = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss");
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
        var healthy = new com.zjcxph.imgapi.dto.resp.OssBrowserPageDTO();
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
            var first = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss");
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertEquals(false, first.get("passed"));
            assertEquals("CRITICAL", first.get("severity"));
            var retry = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss");
            assertEquals(false, retry.get("passed"));
            var pool = (ThreadPoolExecutor) ReflectionTestUtils.getField(service, "ossHealthExecutor");
            assertTrue(pool.getQueue().isEmpty());
            release.countDown();
            assertEquals(true, ((Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss")).get("passed"));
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
            var result = (Map<?, ?>) ReflectionTestUtils.invokeMethod(service, "checkOss");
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
}
