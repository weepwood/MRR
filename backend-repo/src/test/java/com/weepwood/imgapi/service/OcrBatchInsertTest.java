package com.weepwood.imgapi.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.mapper.OcrBatchMapper;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.ocr.OcrEngine;
import com.weepwood.imgapi.ocr.OcrInput;
import com.weepwood.imgapi.ocr.OcrLoadGuard;
import com.weepwood.imgapi.ocr.OcrModels.Create;
import com.weepwood.imgapi.ocr.OcrQualityGate;
import com.weepwood.imgapi.security.MedicalAccess;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OCR 任务与批次创建明细时必须整批写入，避免逐页 INSERT 往返。
 */
class OcrBatchInsertTest {

    @Test
    void createInsertsAllCandidatesInOneBatch() {
        OcrMapper mapper = mock(OcrMapper.class);
        ScanMapper scans = mock(ScanMapper.class);
        MedicalAccess access = mock(MedicalAccess.class);
        OcrEngine engine = mock(OcrEngine.class);
        OcrInput input = mock(OcrInput.class);
        SystemSettingService settings = mock(SystemSettingService.class);
        TransactionTemplate transactions = mock(TransactionTemplate.class);
        ClassificationService classification = mock(ClassificationService.class);
        OcrLoadGuard loadGuard = mock(OcrLoadGuard.class);

        AuthSession actor = new AuthSession();
        actor.setId(42L);
        actor.setUsername("tester");
        when(access.require(42L, "record:read", "ocr:run")).thenReturn(actor);
        when(access.requireWrite(42L, "record:read", "ocr:run")).thenReturn(actor);
        when(settings.getSetting("ocrEnabled")).thenReturn("true");
        when(settings.getSetting("ocrProfile")).thenReturn("fast");
        when(engine.fingerprint("fast")).thenReturn("fingerprint");
        when(mapper.insert(any())).thenReturn(1);
        when(mapper.insertItems(anyString(),any())).thenAnswer(inv -> inv.<List<Integer>>getArgument(1).size());
        when(mapper.planned(anyString(),anyInt())).thenReturn(1);
        when(mapper.creationLock()).thenReturn(true);
        when(mapper.ruleSnapshotLock()).thenReturn(true);
        when(mapper.queued()).thenReturn(0);
        when(mapper.ruleVersion()).thenReturn("rule-v1");
        when(mapper.lexiconVersion()).thenReturn("lex-v1");
        List<Integer> candidates = List.of(11, 12, 13);
        when(mapper.candidates(7L, null)).thenReturn(candidates);
        doAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        }).when(transactions).execute(any());

        OcrJobService service = new OcrJobService(mapper, scans, access, engine, input, settings, transactions, classification, loadGuard);
        var view = service.create(actor, 7L, new Create("idem-key", null));

        verify(access).requireWrite(42L, "record:read", "ocr:run");
        assertThat(view.plannedCount()).isEqualTo(3);
        verify(mapper, times(1)).insertItems(anyString(), eq(candidates));
        verify(mapper, never()).insertItem(anyString(), anyInt());
        verify(mapper, times(1)).planned(anyString(), eq(3));
    }

    @Test
    void batchDispatchInsertsEachArchiveGroupInOneBatch() {
        OcrBatchMapper mapper = mock(OcrBatchMapper.class);
        OcrMapper queue = mock(OcrMapper.class);
        MedicalAccess access = mock(MedicalAccess.class);
        OcrJobService jobs = mock(OcrJobService.class);
        OcrLoadGuard guard = mock(OcrLoadGuard.class);
        TransactionTemplate transactions = mock(TransactionTemplate.class);
        OcrQualityGate quality = mock(OcrQualityGate.class);

        AuthSession actor = new AuthSession();
        actor.setId(42L);
        when(jobs.enabled()).thenReturn(true);
        when(mapper.runnable()).thenReturn(List.of("batch-1"));
        OcrBatchMapper.Batch batch = new OcrBatchMapper.Batch();
        batch.setId("batch-1");
        batch.setStatus("RUNNING");
        batch.setOwnerUserId(42L);
        batch.setCreatedBy("tester");
        batch.setMaxPages(100);
        batch.setCursorId(0);
        batch.setUpperId(1000);
        when(mapper.progress("batch-1")).thenReturn(1);
        when(mapper.lock("batch-1")).thenReturn(batch);
        when(mapper.pending("batch-1")).thenReturn(0);
        when(access.require(42L, "record:read", "ocr:run", "ocr:batch-run")).thenReturn(actor);
        when(guard.allowed()).thenReturn(true);
        when(queue.insert(any())).thenReturn(1);
        when(queue.insertItems(anyString(),any())).thenAnswer(inv -> inv.<List<Integer>>getArgument(1).size());
        when(queue.planned(anyString(),anyInt())).thenReturn(1);
        when(queue.creationLock()).thenReturn(true);
        when(queue.queued()).thenReturn(0);
        when(mapper.candidates(0, 1000, 100)).thenReturn(List.of(
                new OcrBatchMapper.Candidate(10, 5L),
                new OcrBatchMapper.Candidate(11, 5L),
                new OcrBatchMapper.Candidate(12, 6L)));
        when(mapper.busyArchive(5L)).thenReturn(false);
        when(mapper.busyArchive(6L)).thenReturn(false);
        doAnswer(invocation -> {
            java.util.function.Consumer<TransactionStatus> consumer = invocation.getArgument(0);
            consumer.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactions).executeWithoutResult(any());

        OcrBatchService service = new OcrBatchService(mapper, queue, access, jobs, guard, transactions, quality);
        when(mapper.advance("batch-1", 12, 3, false)).thenReturn(1);
        service.dispatch();

        verify(queue, times(1)).insertItems(anyString(), eq(List.of(10, 11)));
        verify(queue, times(1)).insertItems(anyString(), eq(List.of(12)));
        verify(queue, never()).insertItem(anyString(), anyInt());
        verify(queue, times(1)).planned(anyString(), eq(2));
        verify(queue, times(1)).planned(anyString(), eq(1));
        verify(mapper, times(1)).advance("batch-1", 12, 3, false);
    }
}
