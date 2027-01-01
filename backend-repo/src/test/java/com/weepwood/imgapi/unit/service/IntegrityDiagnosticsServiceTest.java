package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.service.IntegrityDiagnosticsService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class IntegrityDiagnosticsServiceTest {
    @Test
    void rejectedRefreshReleasesFlagWithoutQueryingDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        IntegrityDiagnosticsService service = new IntegrityDiagnosticsService(jdbc, 10);
        service.shutdown();
        assertFalse(service.requestRefresh());
        assertEquals(false, service.getSnapshot().get("refreshing"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void shutdownReleasesFlagForDiscardedRefresh() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        IntegrityDiagnosticsService service = new IntegrityDiagnosticsService(jdbc, 10);
        ExecutorService executor = (ExecutorService) ReflectionTestUtils.getField(service, "refreshExecutor");
        assertNotNull(executor);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            executor.execute(() -> {
                try {
                    gate.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(service.requestRefresh());
            assertFalse(service.requestRefresh());
            assertEquals(true, service.getSnapshot().get("refreshing"));
        } finally {
            service.shutdown();
            gate.countDown();
        }
        assertEquals(false, service.getSnapshot().get("refreshing"));
        verifyNoInteractions(jdbc);
    }
}
