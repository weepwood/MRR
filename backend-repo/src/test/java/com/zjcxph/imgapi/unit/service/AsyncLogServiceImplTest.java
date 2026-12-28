package com.zjcxph.imgapi.unit.service;

import com.zjcxph.imgapi.entity.Log;
import com.zjcxph.imgapi.mapper.LogMapper;
import com.zjcxph.imgapi.service.impl.AsyncLogServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AsyncLogServiceImpl 异步日志服务测试")
class AsyncLogServiceImplTest {

    @Mock
    private LogMapper logMapper;

    @InjectMocks
    private AsyncLogServiceImpl asyncLogService;

    private Log newLog(int i) {
        Log log = new Log();
        log.setRequestUri("/api/" + i);
        return log;
    }

    @Test
    void outageRetainsUnwrittenAuditUntilDatabaseRecovers() {
        var log = newLog(1);
        log.setRequestId("synthetic-audit-retry");
        when(logMapper.batchInsert(anyList())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic outage")).thenReturn(1);
        org.mockito.Mockito.lenient().when(logMapper.insert(any(Log.class))).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic outage"));
        asyncLogService.saveLogAsync(log);
        asyncLogService.flushPendingLogs();
        asyncLogService.flushPendingLogs();
        verify(logMapper,times(2)).batchInsert(argThat(rows->rows.size()==1 && rows.getFirst()==log));
    }

    @Test
    void committedBatchWithLostAcknowledgementIsNotInsertedAgain() {
        var log = newLog(1); log.setRequestId("synthetic-committed");
        when(logMapper.batchInsert(anyList())).thenThrow(new org.springframework.dao.DuplicateKeyException("synthetic uncertain commit"));
        when(logMapper.containsAudit(log)).thenReturn(true);
        asyncLogService.saveLogAsync(log);
        asyncLogService.flushPendingLogs();
        verify(logMapper,never()).insert(any());
        org.assertj.core.api.Assertions.assertThat(asyncLogService.pendingCount()).isZero();
    }

    @Test
    void sustainedOutageIsBoundedAndCounted() {
        when(logMapper.batchInsert(anyList())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic outage"));
        for(int i=0;i<1100;i++) asyncLogService.saveLogAsync(newLog(i));
        org.assertj.core.api.Assertions.assertThat(asyncLogService.pendingCount()).isEqualTo(1000);
        org.assertj.core.api.Assertions.assertThat(asyncLogService.droppedCount()).isEqualTo(100);
        verify(logMapper,times(1)).batchInsert(anyList());
    }

    @ParameterizedTest
    @ValueSource(ints = {49, 50, 51})
    void rejectedRowsCannotBlockHealthyRowsOrEachOther(int prefix) {
        var accepted = new ArrayList<Log>();
        var rejected = new HashSet<Log>();
        var input = IntStream.range(0, 1001).mapToObj(this::newLog).toList();
        rejected.addAll(input.subList(0, prefix));
        when(logMapper.batchInsert(anyList())).thenAnswer(call -> {
            List<Log> batch = call.getArgument(0);
            if (batch.stream().anyMatch(rejected::contains)) throw new DataIntegrityViolationException("synthetic");
            accepted.addAll(batch);
            return batch.size();
        });
        when(logMapper.insert(any(Log.class))).thenAnswer(call -> {
            Log row = call.getArgument(0);
            if (rejected.contains(row)) throw new DataIntegrityViolationException("synthetic");
            accepted.add(row);
            return 1;
        });

        input.forEach(asyncLogService::saveLogAsync);
        for (int tick = 0; tick < 4; tick++) {
            asyncLogService.flushPendingLogs();
            assertThat(accepted.size() + asyncLogService.pendingCount() + asyncLogService.droppedCount()).isEqualTo(input.size());
        }
        assertThat(accepted).hasSize(input.size() - prefix).containsExactlyInAnyOrderElementsOf(input.subList(prefix, input.size()));
        assertThat(asyncLogService.pendingCount()).isEqualTo(prefix);
        assertThat(asyncLogService.droppedCount()).isZero();

        // The last row in a second retry batch can recover while the first batch still fails.
        Log recovered = input.get(prefix - 1);
        rejected.remove(recovered);
        asyncLogService.flushPendingLogs();
        asyncLogService.flushPendingLogs();
        assertThat(accepted).containsOnlyOnce(recovered);
        assertThat(asyncLogService.pendingCount()).isEqualTo(prefix - 1);
        rejected.clear();
        asyncLogService.destroy();
        assertThat(asyncLogService.pendingCount()).isZero();
        assertThat(accepted).containsExactlyInAnyOrderElementsOf(input);
    }

    @Test
    void outageDuringReconciliationPausesFreshWritesAndNeverReplaysAnAcknowledgedRow() {
        var uncertain = newLog(0);
        uncertain.setRequestId("synthetic-uncertain");
        var outage = new org.springframework.dao.DataAccessResourceFailureException("synthetic outage");
        when(logMapper.batchInsert(anyList())).thenThrow(outage).thenAnswer(call -> {
            List<Log> batch = call.getArgument(0);
            assertThat(batch).doesNotContain(uncertain);
            return batch.size();
        });
        when(logMapper.containsAudit(uncertain)).thenThrow(outage).thenReturn(true);
        asyncLogService.saveLogAsync(uncertain);
        asyncLogService.flushPendingLogs();
        for (int i = 1; i <= 50; i++) asyncLogService.saveLogAsync(newLog(i));

        asyncLogService.flushPendingLogs();
        assertThat(asyncLogService.pendingCount()).isEqualTo(51);
        verify(logMapper, times(1)).batchInsert(anyList());
        verify(logMapper, times(1)).containsAudit(uncertain);
        asyncLogService.flushPendingLogs();
        assertThat(asyncLogService.pendingCount()).isOne();
        asyncLogService.flushPendingLogs();
        assertThat(asyncLogService.pendingCount()).isZero();
        verify(logMapper, never()).insert(any(Log.class));
        verify(logMapper, times(2)).containsAudit(uncertain);
    }

    @Test
    void inFlightSlotsAreReservedAndConcurrentFlushDoesNotWriteTwice() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var accepted = new ArrayList<Log>();
        when(logMapper.batchInsert(anyList())).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            List<Log> batch = call.getArgument(0);
            accepted.addAll(batch);
            return batch.size();
        });
        try (var writer = Executors.newSingleThreadExecutor()) {
            var active = writer.submit(() -> {
                for (int i = 0; i < 50; i++) asyncLogService.saveLogAsync(newLog(i));
            });
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                for (int i = 50; i <= 1000; i++) asyncLogService.saveLogAsync(newLog(i));
                asyncLogService.flushPendingLogs();
                assertThat(asyncLogService.pendingCount()).isEqualTo(1000);
                assertThat(asyncLogService.droppedCount()).isOne();
                verify(logMapper, times(1)).batchInsert(anyList());
            } finally {
                release.countDown();
            }
            active.get(5, TimeUnit.SECONDS);
        }
        asyncLogService.destroy();
        assertThat(accepted).hasSize(1000).doesNotHaveDuplicates();
        assertThat(asyncLogService.pendingCount()).isZero();
    }

    @Nested
    @DisplayName("saveLogAsync — 缓冲区累积与刷新")
    class SaveLogAsyncBuffer {

        @Test
        @DisplayName("定时刷新未达到批次阈值的日志")
        void scheduledFlush_flushesRemainingLogs() {
            asyncLogService.saveLogAsync(newLog(1));

            asyncLogService.flushPendingLogs();

            verify(logMapper).batchInsert(argThat(logs -> logs.size() == 1));
        }

        @Test
        @DisplayName("定时刷新在缓冲区为空时不写库")
        void scheduledFlush_emptyBuffer_noop() {
            asyncLogService.flushPendingLogs();

            verifyNoInteractions(logMapper);
        }

        @Test
        @DisplayName("未达批次阈值(50)时不写库")
        void saveLogAsync_underBatchSize_noFlush() {
            for (int i = 0; i < 49; i++) {
                asyncLogService.saveLogAsync(newLog(i));
            }
            verifyNoInteractions(logMapper);
        }

        @Test
        @DisplayName("达到批次阈值(50)时触发批量写入")
        void saveLogAsync_reachesBatchSize_flushes() {
            for (int i = 0; i < 50; i++) {
                asyncLogService.saveLogAsync(newLog(i));
            }
            // 实现调用 batchInsert 一次（传入 50 条），而非逐条 insert
            verify(logMapper).batchInsert(anyList());
            verify(logMapper, never()).insert(any(Log.class));
        }

        @Test
        @DisplayName("destroy 刷新缓冲区剩余日志")
        void destroy_flushesRemaining() {
            for (int i = 0; i < 10; i++) {
                asyncLogService.saveLogAsync(newLog(i));
            }
            verifyNoInteractions(logMapper);

            asyncLogService.destroy();

            // destroy 调用 batchInsertLogs -> batchInsert 一次（传入 10 条）
            verify(logMapper).batchInsert(anyList());
            verify(logMapper, never()).insert(any(Log.class));
        }

        @Test
        @DisplayName("缓冲区为空时 destroy 不写库")
        void destroy_emptyBuffer_noFlush() {
            asyncLogService.destroy();
            verifyNoInteractions(logMapper);
        }

        @Test
        @DisplayName("批量插入失败时逐条重试，不抛出（saveLogAsync 吞异常）")
        void saveLogAsync_batchFails_retriesOneByOne() {
            // batchInsert 抛异常 -> 触发 retryInsertOneByOne 逐条 insert（50 次）
            when(logMapper.batchInsert(anyList()))
                    .thenThrow(new RuntimeException("db down"));

            for (int i = 0; i < 50; i++) {
                asyncLogService.saveLogAsync(newLog(i));
            }

            // batchInsert 失败 1 次 → retryInsertOneByOne 逐条 insert 50 次
            verify(logMapper).batchInsert(anyList());
            verify(logMapper, times(50)).insert(any(Log.class));
        }
    }

    @Nested
    @DisplayName("batchSaveLogsAsync — 显式批量")
    class BatchSaveLogsAsync {

        @Test
        @DisplayName("空列表直接短路返回")
        void batchSaveLogsAsync_emptyList_returns() {
            asyncLogService.batchSaveLogsAsync(new ArrayList<>());
            verifyNoInteractions(logMapper);
        }

        @Test
        @DisplayName("null 列表直接短路返回")
        void batchSaveLogsAsync_nullList_returns() {
            asyncLogService.batchSaveLogsAsync(null);
            verifyNoInteractions(logMapper);
        }

        @Test
        @DisplayName("非空列表批量 insert")
        void batchSaveLogsAsync_insertsEach() {
            List<Log> logs = List.of(newLog(1), newLog(2), newLog(3));

            asyncLogService.batchSaveLogsAsync(logs);

            // 实现调用 batchInsert 一次（传入 3 条）
            verify(logMapper).batchInsert(anyList());
            verify(logMapper, never()).insert(any(Log.class));
        }

        @Test
        @DisplayName("batchInsert 抛异常时向上抛出（不吞异常）")
        void batchSaveLogsAsync_propagatesException() {
            List<Log> logs = List.of(newLog(1));
            when(logMapper.batchInsert(anyList())).thenThrow(new RuntimeException("boom"));

            assertThatThrownBy(() -> asyncLogService.batchSaveLogsAsync(logs))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("boom");
        }
    }
}
