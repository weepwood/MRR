package com.weepwood.imgapi.scheduler;

import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.setting.SettingRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LogRetentionCleanerTest {
    private final LogMapper mapper=mock(LogMapper.class);
    private final RuntimeSettingStore settings=mock(RuntimeSettingStore.class);
    private final LogRetentionCleaner cleaner=new LogRetentionCleaner(mapper,settings);
    private final LocalDateTime cutoff=LocalDateTime.of(2020,1,1,0,0);

    @BeforeEach void setup(){
        when(settings.retentionEnabled()).thenReturn(true);
        when(settings.retentionLimit(SettingRegistry.ACCESS_LOG_RETENTION_DAYS)).thenReturn(1095);
        when(settings.retentionLimit(SettingRegistry.ACCESS_LOG_CLEANUP_BATCH_SIZE)).thenReturn(100);
        when(settings.retentionLimit(SettingRegistry.ACCESS_LOG_CLEANUP_MAX_BATCHES)).thenReturn(2);
    }

    @Test void interruptAfterCommittedBatchPreventsNextDelete() {
        when(mapper.deleteOlderThan(cutoff,100)).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return 100;
        });
        try {
            var result = cleaner.cleanupNow(cutoff);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(result.isSuccess()).isFalse();
            assertThat(result.getDeleted()).isEqualTo(100);
            assertThat(result.getBatches()).isOne();
            assertThat(result.isDeletionOutcomeUncertain()).isFalse();
            assertThat(result.isRemainingCountKnown()).isFalse();
            verify(mapper).deleteOlderThan(cutoff,100);
            verifyNoMoreInteractions(mapper);
        } finally {
            Thread.interrupted();
        }
    }

    @Test void longerRetentionStopsBeforeNextDeletion() {
        when(settings.retentionLimit(SettingRegistry.ACCESS_LOG_RETENTION_DAYS)).thenReturn(1095, 1095, 3650);
        when(mapper.deleteOlderThan(cutoff,100)).thenReturn(100);
        var result = cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getDeleted()).isEqualTo(100);
        assertThat(result.getBatches()).isOne();
        assertThat(result.isDeletionOutcomeUncertain()).isFalse();
        assertThat(result.isRemainingCountKnown()).isFalse();
        verify(mapper).deleteOlderThan(cutoff,100);
        verifyNoMoreInteractions(mapper);
    }

    @Test void policyReadFailureBetweenBatchesPreservesConfirmedDeletion() {
        when(settings.retentionEnabled()).thenReturn(true,true).thenThrow(new IllegalStateException("offline"));
        when(mapper.deleteOlderThan(cutoff,100)).thenReturn(80);
        var result = cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isDeletionOutcomeUncertain()).isFalse();
        assertThat(result.getDeleted()).isEqualTo(80);
        verify(mapper).deleteOlderThan(cutoff,100);
    }

    @Test void disablingScheduledCleanupStopsNextBatch() {
        when(settings.retentionEnabled()).thenReturn(true,true,false);
        when(mapper.deleteOlderThan(any(),eq(100))).thenReturn(100);
        cleaner.cleanExpiredLogs();
        verify(mapper).deleteOlderThan(any(),eq(100));
    }

    @Test void manualRequestCannotShortenConfiguredRetention() {
        var result = cleaner.cleanupNow(LocalDateTime.now().minusDays(1));
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isSkipped()).isTrue();
        verifyNoInteractions(mapper);
    }

    @Test void outOfRangeDeletionAcknowledgementStopsAfterConfirmedBatches() {
        when(mapper.deleteOlderThan(cutoff, 100)).thenReturn(100, 101);
        var result = cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isDeletionOutcomeUncertain()).isTrue();
        assertThat(result.getDeleted()).isEqualTo(100);
        assertThat(result.getBatches()).isEqualTo(1);
        verify(mapper, never()).countOlderThan(any());
    }

    @Test void negativeDeleteCountIsNotAnEmptyBatch() {
        when(mapper.deleteOlderThan(cutoff, 100)).thenReturn(-1);
        var result = cleaner.cleanupNow(cutoff);
        assertThat(result.isDeletionOutcomeUncertain()).isTrue();
        assertThat(result.isSuccess()).isFalse();
        verify(mapper, never()).countOlderThan(any());
    }

    @Test void retainsConfirmedBatchesWhenLaterDeletionFails(){
        when(mapper.deleteOlderThan(cutoff,100)).thenReturn(100).thenThrow(new IllegalStateException("synthetic-private-detail"));
        var result=cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getDeleted()).isEqualTo(100);
        assertThat(result.getBatches()).isEqualTo(1);
        assertThat(result.getMessage()).doesNotContain("synthetic-private-detail");
        assertThat(result.isDeletionOutcomeUncertain()).isTrue();
        assertThat(result.isRemainingCountKnown()).isFalse();
        verify(mapper,never()).countOlderThan(any());
    }

    @Test void retainsConfirmedBatchesWhenRemainingCountFails(){
        when(mapper.deleteOlderThan(cutoff,100)).thenReturn(100,0);
        when(mapper.countOlderThan(cutoff)).thenThrow(new IllegalStateException("synthetic-private-detail"));
        var result=cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getDeleted()).isEqualTo(100);
        assertThat(result.getBatches()).isEqualTo(1);
        assertThat(result.getMessage()).doesNotContain("synthetic-private-detail");
        assertThat(result.isDeletionOutcomeUncertain()).isFalse();
        assertThat(result.isRemainingCountKnown()).isFalse();
    }

    @Test void capsBatchesAndReportsRemainingRows(){
        when(mapper.deleteOlderThan(cutoff,100)).thenReturn(100);
        when(mapper.countOlderThan(cutoff)).thenReturn(50);
        var result=cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getDeleted()).isEqualTo(200);
        assertThat(result.getBatches()).isEqualTo(2);
        assertThat(result.getRemainingOlderThanCutoff()).isEqualTo(50);
        assertThat(result.isRemainingCountKnown()).isTrue();
        verify(mapper,times(2)).deleteOlderThan(cutoff,100);
    }

    @Test void scheduledAndManualCleanupDoNotOverlap() throws Exception {
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        when(mapper.deleteOlderThan(any(),eq(100))).thenAnswer(invocation->{
            entered.countDown();
            if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("test gate timeout");
            return 0;
        });
        try(var pool=Executors.newSingleThreadExecutor()){
            var scheduled=pool.submit(cleaner::cleanExpiredLogs);
            try {
                assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
                var result=cleaner.cleanupNow(cutoff);
                assertThat(result.isSkipped()).isTrue();
                verify(mapper,times(1)).deleteOlderThan(any(),eq(100));
            } finally {release.countDown();}
            scheduled.get(5,TimeUnit.SECONDS);
            assertThat(cleaner.cleanupNow(cutoff).isSuccess()).isTrue();
        }
    }

    @Test void disabledScheduledCleanupDoesNotDelete(){
        when(settings.retentionEnabled()).thenReturn(false);
        cleaner.cleanExpiredLogs();
        verifyNoInteractions(mapper);
    }

    @Test void corruptedRetentionCannotFallBackToShorterPolicy() {
        var config = new com.weepwood.imgapi.config.LogRetentionProperties();
        config.setEnabled(true);
        var settingsMapper = mock(com.weepwood.imgapi.mapper.SystemSettingMapper.class);
        when(settingsMapper.findByKey(SettingRegistry.ACCESS_LOG_RETENTION_DAYS)).thenReturn(
                new com.weepwood.imgapi.entity.SystemSetting(SettingRegistry.ACCESS_LOG_RETENTION_DAYS, "99999", null));
        var guarded = new LogRetentionCleaner(mapper, new RuntimeSettingStore(settingsMapper, new SettingRegistry(config)));
        org.assertj.core.api.Assertions.assertThatThrownBy(guarded::cleanupNow)
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        verifyNoInteractions(mapper);
    }

    @Test void policyChangeBeforeFirstBatchPreventsDeletion() {
        when(settings.retentionLimit(SettingRegistry.ACCESS_LOG_RETENTION_DAYS)).thenReturn(1095, 3650);
        var result = cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isDeletionOutcomeUncertain()).isFalse();
        verifyNoInteractions(mapper);
    }

    @Test void invalidRemainingCountPreservesConfirmedDeletion() {
        when(mapper.deleteOlderThan(cutoff,100)).thenReturn(10,0);
        when(mapper.countOlderThan(cutoff)).thenReturn(-1);
        var result = cleaner.cleanupNow(cutoff);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRemainingCountKnown()).isFalse();
        assertThat(result.getDeleted()).isEqualTo(10);
    }

    @Test void concurrentExpiryNeverReportsEmptyWhenRowsRemain() {
        when(mapper.deleteOlderThan(cutoff,100)).thenReturn(0);
        when(mapper.countOlderThan(cutoff)).thenReturn(3);
        var result = cleaner.cleanupNow(cutoff);
        assertThat(result.getRemainingOlderThanCutoff()).isEqualTo(3);
        assertThat(result.getMessage()).contains("expired logs remain");
    }
}
