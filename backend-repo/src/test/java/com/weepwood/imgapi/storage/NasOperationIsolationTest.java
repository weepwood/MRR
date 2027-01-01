package com.weepwood.imgapi.storage;

import org.junit.jupiter.api.Test;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.Set;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NasOperationIsolationTest {
    @Test
    void queuedTimeoutReleasesOnlyTheUnstartedOperation() throws Exception {
        var entered = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        try (var isolation = new NasOperationIsolation(1, Set.of("busy", "queued"));
             var caller = Executors.newSingleThreadExecutor()) {
            var busy = caller.submit(() -> isolation.call("busy", Duration.ofSeconds(5), started -> {
                started.run();
                entered.countDown();
                try {
                    unblock.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException(interrupted);
                }
                return 42;
            }, ignored -> {}));
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                for (int i = 0; i < 3; i++) {
                    assertThatThrownBy(() -> isolation.call("queued", Duration.ofMillis(30),
                            started -> { throw new AssertionError("expired task ran"); }, ignored -> {}))
                            .isInstanceOf(SocketTimeoutException.class);
                }
                assertThatThrownBy(() -> isolation.call("busy", Duration.ofSeconds(1),
                        started -> 0, ignored -> {})).isInstanceOf(SourcePermitGuard.CapacityException.class);
            } finally {
                unblock.countDown();
            }
            assertThat(busy.get(2, TimeUnit.SECONDS)).isEqualTo(42);
            int recovered = isolation.call("queued", Duration.ofSeconds(1), started -> 7, ignored -> {});
            assertThat(recovered).isEqualTo(7);
        }
    }

    @Test
    void successfulMetadataCallReturnsWithNodeSlotAvailable() throws Exception {
        // Independent sources create scheduling pressure without legitimately
        // contending for the same node slot. A completed call must release it.
        try (var executor = Executors.newFixedThreadPool(4)) {
            var checks = new ArrayList<Future<Integer>>();
            for (int worker = 0; worker < 4; worker++) {
                checks.add(executor.submit(() -> {
                    try (var isolation = new NasOperationIsolation(2, Set.of("synthetic-a", "synthetic-b"))) {
                        for (int i = 0; i < 100000; i++) {
                            long size = isolation.<Long>call("synthetic-a", Duration.ofSeconds(2), started -> {
                                started.run();
                                return 9L;
                            }, ignored -> {});
                            assertThat(size).isEqualTo(9L);
                        }
                    }
                    return 100000;
                }));
            }
            for (var check : checks) {
                assertThat(check.get(60, TimeUnit.SECONDS)).isEqualTo(100000);
            }
        }
    }
}
