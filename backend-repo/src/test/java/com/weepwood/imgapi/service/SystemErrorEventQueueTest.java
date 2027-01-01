package com.weepwood.imgapi.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.weepwood.imgapi.entity.SystemErrorEvent;
import com.weepwood.imgapi.mapper.SystemErrorEventMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SystemErrorEventQueueTest {
    private LoggingEvent event(LoggerContext context) {
        var event = new LoggingEvent(getClass().getName(), context.getLogger("synthetic.queue"),
                Level.ERROR, "Synthetic operation failed", null, null);
        event.setMDCPropertyMap(Map.of());
        return event;
    }

    @Test void concurrentFlushDoesNotStartSecondConsumer() throws Exception {
        var mapper = mock(SystemErrorEventMapper.class);
        var service = new SystemErrorEventService(mapper);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        when(mapper.upsert(any())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return 1;
        });
        var context = new LoggerContext();
        try (var executor = Executors.newFixedThreadPool(2)) {
            service.capture(event(context));
            var first = executor.submit(service::flushPending);
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                service.capture(event(context));
                executor.submit(service::flushPending).get(2, TimeUnit.SECONDS);
                assertThat(calls.get()).isEqualTo(1);
            } finally { release.countDown(); }
            first.get(2, TimeUnit.SECONDS);
            service.flushPending();
            assertThat(calls.get()).isEqualTo(2);
        } finally { service.destroy(); context.stop(); }
    }

    @Test void fullQueuePreservesUnconfirmedHeadAndRejectsNewEventDuringWrite() throws Exception {
        var mapper = mock(SystemErrorEventMapper.class);
        var service = new SystemErrorEventService(mapper);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempts = new ArrayList<String>();
        when(mapper.upsert(any())).thenAnswer(invocation -> {
            SystemErrorEvent row = invocation.getArgument(0);
            attempts.add(row.getProjectionEventId());
            if (attempts.size() == 1) {
                entered.countDown();
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
                throw new IllegalStateException("synthetic outage");
            }
            return 1;
        });
        var context = new LoggerContext();
        try (var executor = Executors.newSingleThreadExecutor()) {
            for (int i = 0; i < 5000; i++) service.capture(event(context));
            var first = executor.submit(service::flushPending);
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                service.capture(event(context));
            } finally { release.countDown(); }
            first.get(2, TimeUnit.SECONDS);
            service.flushPending();
            assertThat(attempts).hasSize(251); // first failed attempt + one 250-event flush
            for (int i = 0; i < 20; i++) service.flushPending();
            assertThat(attempts).hasSize(5001);
            assertThat(attempts.get(1)).isEqualTo(attempts.getFirst());
            assertThat(attempts.stream().skip(1).distinct().count()).isEqualTo(5000);
        } finally { service.destroy(); context.stop(); }
    }

    @Test void ownServiceLoggerWarningsAreNotCaptured() {
        var mapper = mock(SystemErrorEventMapper.class);
        var service = new SystemErrorEventService(mapper);
        var context = new LoggerContext();
        try {
            LoggingEvent own = new LoggingEvent(getClass().getName(),
                    context.getLogger(SystemErrorEventService.class.getName()),
                    Level.WARN, "运行错误事件队列已满，丢弃事件数量: 1", null, null);
            own.setMDCPropertyMap(Map.of());
            service.capture(own);
            service.flushPending();
            verify(mapper, never()).upsert(any());
        } finally { service.destroy(); context.stop(); }
    }

    @Test void destructionStopsFurtherWritesWithoutWaitingForInFlightDatabaseCall() throws Exception {
        var mapper = mock(SystemErrorEventMapper.class);
        var service = new SystemErrorEventService(mapper);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(mapper.upsert(any())).thenAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return 1;
        });
        var context = new LoggerContext();
        try (var executor = Executors.newFixedThreadPool(2)) {
            service.capture(event(context));
            service.capture(event(context));
            var first = executor.submit(service::flushPending);
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                executor.submit(service::destroy).get(2, TimeUnit.SECONDS);
                service.capture(event(context));
            } finally { release.countDown(); }
            first.get(2, TimeUnit.SECONDS);
            service.flushPending();
            service.destroy();
            verify(mapper, times(1)).upsert(any());
        } finally { service.destroy(); context.stop(); }
    }
}
