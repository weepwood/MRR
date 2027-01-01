package com.weepwood.imgapi.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class QualityTaskConnectionsTest {
    @Test
    void lateUninterruptibleAcquisitionClosesConnectionWithoutReturningIt() throws Exception {
        var source=mock(DataSource.class);
        var connection=mock(Connection.class);
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var closed=new CountDownLatch(1);
        when(source.getConnection()).thenAnswer(call->{
            entered.countDown();
            for (;;) {
                try { release.await(); break; }
                catch (InterruptedException ignored) { /* simulate a driver ignoring interrupt */ }
            }
            return connection;
        });
        doAnswer(call->{closed.countDown();return null;}).when(connection).close();
        var budget=new QualityTaskConnections();
        try {
            assertThatThrownBy(()->budget.acquire(source,System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(200)))
                    .isInstanceOf(QueryTimeoutException.class);
            assertThat(entered.getCount()).isZero();
            verify(connection,never()).close();
        } finally {release.countDown();}
        assertThat(closed.await(2,TimeUnit.SECONDS)).isTrue();
        verify(connection,times(1)).close();
    }

    @Test
    void successfulHandoffDoesNotCloseConnectionBeforeCaller() throws Exception {
        var source=mock(DataSource.class);
        var connection=mock(Connection.class);
        when(source.getConnection()).thenReturn(connection);
        var budget=new QualityTaskConnections();
        try(var result=budget.acquire(source,System.nanoTime()+TimeUnit.SECONDS.toNanos(2))) {
            assertThat(result).isSameAs(connection);
            verify(connection,never()).close();
        }
        verify(connection,times(1)).close();
    }

    @Test
    void poolRuntimeFailureIsReportedAsConnectionErrorInsteadOfWaitingForTimeout() throws Exception {
        var source = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(source.getConnection()).thenThrow(new IllegalStateException("synthetic driver detail"))
                .thenReturn(connection);
        var budget = new QualityTaskConnections();
        assertThatThrownBy(() -> budget.acquire(source, System.nanoTime() + TimeUnit.SECONDS.toNanos(1)))
                .isInstanceOf(java.sql.SQLException.class)
                .hasMessageNotContaining("synthetic driver detail");
        try (var result = budget.acquire(source, System.nanoTime() + TimeUnit.SECONDS.toNanos(2))) {
            assertThat(result).isSameAs(connection);
        }
        verify(connection).close();
    }

    @Test
    void saturatedWorkersRejectFifthAcquisitionAndRecoverAfterDriverFailure() throws Exception {
        var source = mock(DataSource.class);
        var entered = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        var budget = new QualityTaskConnections();
        when(source.getConnection()).thenAnswer(call -> {
            entered.countDown();
            release.await();
            throw new IllegalStateException("synthetic failure");
        });
        try (var callers = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var attempts = new java.util.ArrayList<java.util.concurrent.Future<Connection>>();
            try {
                for (int i = 0; i < 4; i++) {
                    attempts.add(callers.submit(() -> budget.acquire(source,
                            System.nanoTime() + TimeUnit.SECONDS.toNanos(5))));
                }
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> budget.acquire(source, System.nanoTime() + TimeUnit.SECONDS.toNanos(1)))
                        .isInstanceOf(QueryTimeoutException.class).hasMessageContaining("容量已满");
                verify(source, times(4)).getConnection();
            } finally {
                release.countDown();
            }
            for (var attempt : attempts) {
                assertThatThrownBy(() -> attempt.get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(java.sql.SQLException.class);
            }
        }
        var healthy = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(healthy.getConnection()).thenReturn(connection);
        try (var result = budget.acquire(healthy, System.nanoTime() + TimeUnit.SECONDS.toNanos(2))) {
            assertThat(result).isSameAs(connection);
        }
        verify(connection).close();
    }
}
