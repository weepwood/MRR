package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.config.ScanQueryCacheInvalidation;
import com.weepwood.imgapi.dto.req.ArchiveBoxRecordRequest;
import com.weepwood.imgapi.entity.ArchiveBoxRecord;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveBoxDataExchangeService;
import com.weepwood.imgapi.service.StatisticsDataExchangeService;
import com.weepwood.imgapi.service.impl.ArchiveBoxRecordServiceImpl;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import com.weepwood.imgapi.exception.BusinessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ArchiveIdentityCacheInvalidationTest {
    private final CacheManager caches = new ConcurrentMapCacheManager(CacheConfig.SCAN_QUERY_CACHES.toArray(String[]::new));
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final TabularImportFileReader reader = new TabularImportFileReader();

    private void warm() {
        for (String name : CacheConfig.SCAN_QUERY_CACHES) caches.getCache(name).put("key","old");
    }
    private void assertWarm(boolean expected) {
        for (String name : CacheConfig.SCAN_QUERY_CACHES)
            assertThat(caches.getCache(name).get("key") != null).as(name).isEqualTo(expected);
    }
    private void begin() { TransactionSynchronizationManager.initSynchronization(); }
    private void commit() {
        var callbacks=TransactionSynchronizationManager.getSynchronizations();
        callbacks.forEach(TransactionSynchronization::afterCommit);
        callbacks.forEach(c->c.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        TransactionSynchronizationManager.clearSynchronization();
    }
    @AfterEach
    void cleanup() {
        if(TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.getSynchronizations().forEach(c->c.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
    private static MockMultipartFile csv(String value) {
        return new MockMultipartFile("file","synthetic.csv","text/csv",value.getBytes(StandardCharsets.UTF_8));
    }
    private MockMultipartFile statisticsFile() {
        return csv("""
                bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate
                10000001,C01,U01,2026-01-02,synthetic,12,20000001,synthetic,,,
                """);
    }
    private MockMultipartFile boxFile() {
        return csv("""
                bah,sjh,box_no,expected_box_no,status,remark
                10000001,20000001,A,A,NORMAL,
                """);
    }

    @Test
    void statisticsImportEvictsOnlyAfterCommit() throws Exception {
        org.mockito.Mockito.when(jdbc.queryForObject("SHOW transaction_isolation",String.class)).thenReturn("read committed");
        warm(); begin();
        when(jdbc.update(contains("insert into mr_statistics"))).thenReturn(1);
        var result=new StatisticsDataExchangeService(jdbc,reader,access,caches).importStatistics(statisticsFile(),false);
        assertThat(result.canImport()).isTrue();
        assertWarm(true);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        commit(); assertWarm(false);
    }

    @Test
    void boxImportEvictsOnlyAfterCommit() throws Exception {
        org.mockito.Mockito.when(jdbc.queryForObject("SHOW transaction_isolation",String.class)).thenReturn("read committed");
        warm(); begin();
        when(jdbc.queryForObject(contains("SELECT EXISTS"),eq(Boolean.class))).thenReturn(false);
        when(jdbc.update(contains("insert into mr_archive_box_record"))).thenReturn(1);
        var result=new ArchiveBoxDataExchangeService(jdbc,reader,access,caches).importArchiveBoxes(boxFile(),false);
        assertThat(result.canImport()).isTrue();
        assertWarm(true);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        commit(); assertWarm(false);
    }

    @Test
    void dryRunsDoNotScheduleInvalidation() throws Exception {
        warm(); begin();
        assertThat(new StatisticsDataExchangeService(jdbc,reader,access,caches).importStatistics(statisticsFile(),true).canImport()).isTrue();
        assertThat(new ArchiveBoxDataExchangeService(jdbc,reader,access,caches).importArchiveBoxes(boxFile(),true).canImport()).isTrue();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        commit(); assertWarm(true);
    }

    @Test
    void rollbackDoesNotInvalidate() {
        warm(); begin();
        ScanQueryCacheInvalidation.afterCommit(caches);
        cleanup(); assertWarm(true);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"noInsert", "missingId", "noUpdate", "missingRead", "wrongId"})
    void unsuccessfulBoxWritesCannotScheduleInvalidation(String failure) {
        warm(); begin();
        var mapper = mock(ArchiveBoxRecordMapper.class);
        var service = new ArchiveBoxRecordServiceImpl(mapper, access, caches);
        var request = new ArchiveBoxRecordRequest();
        request.setBah("10000001");
        request.setBoxNo("A");
        var row = new ArchiveBoxRecord();
        row.setId(42L);
        row.setBah(request.getBah());
        if ("noInsert".equals(failure) || "missingId".equals(failure)) {
            when(mapper.insert(any())).thenReturn("noInsert".equals(failure) ? 0 : 1);
            assertThatThrownBy(() -> service.create(request)).isInstanceOf(BusinessException.class);
        } else {
            when(mapper.lockCodes(42L)).thenReturn(row);
            when(mapper.updateDetails(any())).thenReturn("noUpdate".equals(failure) ? 0 : 1);
            var other = new ArchiveBoxRecord();
            other.setId(43L);
            when(mapper.findById(42L)).thenReturn("missingRead".equals(failure) ? null : other);
            assertThatThrownBy(() -> service.update(42L, request)).isInstanceOf(BusinessException.class);
            if ("noUpdate".equals(failure)) verify(mapper, never()).findById(anyLong());
        }
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        assertWarm(true);
    }

    @Test
    void boxMutationSchedulesInvalidationOnlyForChangedRows() {
        warm(); begin();
        var mapper=mock(ArchiveBoxRecordMapper.class);
        when(mapper.insert(any(ArchiveBoxRecord.class))).thenAnswer(call -> {
            call.<ArchiveBoxRecord>getArgument(0).setId(42L);
            return 1;
        });
        var saved = new ArchiveBoxRecord();
        saved.setId(42L);
        when(mapper.findById(42L)).thenReturn(saved);
        var request=new ArchiveBoxRecordRequest();
        request.setBah("10000001");request.setSjh("20000001");request.setBoxNo("A");
        var service=new ArchiveBoxRecordServiceImpl(mapper,access,caches);
        service.create(request);
        assertWarm(true);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        commit(); assertWarm(false);
        warm(); begin();
        assertThat(service.delete(42L, "a".repeat(64))).isFalse();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        commit(); assertWarm(true);
    }

    @Test
    void missingScanReadbackFailsBeforeCacheInvalidation() {
        var mapper = mock(com.weepwood.imgapi.mapper.ScanMapper.class);
        var service = new com.weepwood.imgapi.service.impl.ScanServiceImpl(mapper,
                mock(com.weepwood.imgapi.service.ImageTypeService.class), access, caches);
        var scan = new com.weepwood.imgapi.entity.Scan();
        scan.setId(1);
        when(mapper.insert(scan)).thenReturn(1);
        warm(); begin();
        assertThatThrownBy(() -> service.create(scan)).isInstanceOf(BusinessException.class);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        assertWarm(true);
    }

    @Test
    void scanCreateUpdateDeleteCoalesceUntilOuterCommit() {
        var mapper=mock(com.weepwood.imgapi.mapper.ScanMapper.class);
        var service=new com.weepwood.imgapi.service.impl.ScanServiceImpl(mapper,
                mock(com.weepwood.imgapi.service.ImageTypeService.class),access,caches);
        var scan=new com.weepwood.imgapi.entity.Scan();
        scan.setId(1); scan.setBah("123");
        when(mapper.insert(scan)).thenReturn(1);
        when(mapper.update(scan)).thenReturn(1);
        when(mapper.softDeleteById(1)).thenReturn(1);
        when(mapper.findById(1)).thenReturn(scan);
        warm(); begin();
        assertThat(service.create(scan)).isSameAs(scan);
        assertThat(service.update(scan)).isSameAs(scan);
        assertThat(service.softDeleteById(1)).isTrue();
        assertWarm(true);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        commit(); assertWarm(false);
    }

    @Test
    void unsuccessfulScanWritesDoNotEvictAndRollbackPreservesCache() {
        var mapper=mock(com.weepwood.imgapi.mapper.ScanMapper.class);
        var service=new com.weepwood.imgapi.service.impl.ScanServiceImpl(mapper,
                mock(com.weepwood.imgapi.service.ImageTypeService.class),access,caches);
        var scan=new com.weepwood.imgapi.entity.Scan(); scan.setId(1);
        warm(); begin();
        assertThat(service.create(scan)).isNull();
        assertThat(service.update(scan)).isNull();
        assertThat(service.softDeleteById(1)).isFalse();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
        commit(); assertWarm(true);
        begin(); when(mapper.softDeleteById(1)).thenReturn(1);
        assertThat(service.softDeleteById(1)).isTrue();
        assertWarm(true); cleanup(); assertWarm(true);
    }

    @Test
    void classificationOwnerSchedulesOnlyAfterSuccessfulAuditAndCoalesces() {
        var mapper=mock(com.weepwood.imgapi.mapper.ClassificationMapper.class);
        var service=new com.weepwood.imgapi.service.ImageTypeService(mapper,
                mock(com.weepwood.imgapi.mapper.OcrMapper.class),access,
                mock(com.weepwood.imgapi.ocr.OcrInput.class),
                mock(org.springframework.transaction.support.TransactionTemplate.class),caches);
        var scan=new com.weepwood.imgapi.mapper.ClassificationMapper.TypeState();
        scan.setId(1); scan.setTypeVersion(2);
        var actor=new com.weepwood.imgapi.common.AuthSession();
        when(mapper.change(1,15,2)).thenReturn(1);
        when(mapper.audit(scan,15,"MANUAL_EDIT",null,actor,org.slf4j.MDC.get("requestId"),3,"HUMAN",null,null,null)).thenReturn(1);
        warm(); begin();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.apply(scan,15,"MANUAL_EDIT",null,actor);
            ScanQueryCacheInvalidation.afterCommit(caches);
            assertWarm(true);
            assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
            commit(); assertWarm(false);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void separateCacheManagersAreNotDeduplicatedTogether() {
        var other=new ConcurrentMapCacheManager(CacheConfig.SCAN_QUERY_CACHES.toArray(String[]::new));
        other.getCache(CacheConfig.SCAN_BY_ID).put("key","old");
        warm(); begin();
        ScanQueryCacheInvalidation.afterCommit(caches);
        ScanQueryCacheInvalidation.afterCommit(caches);
        ScanQueryCacheInvalidation.afterCommit(other);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(2);
        commit(); assertWarm(false);
        assertThat(other.getCache(CacheConfig.SCAN_BY_ID).get("key")).isNull();
    }

    @Test
    void failureOfOneCacheDoesNotSkipOtherCachesAfterCommit() {
        var manager=mock(CacheManager.class);
        var failing=mock(Cache.class);
        var surviving=mock(Cache.class);
        when(manager.getCache(CacheConfig.SCAN_BY_BAH)).thenReturn(failing);
        when(manager.getCache(CacheConfig.SCAN_BY_ID)).thenReturn(surviving);
        doThrow(new IllegalStateException("synthetic")).when(failing).clear();
        begin(); ScanQueryCacheInvalidation.afterCommit(manager);
        verifyNoInteractions(failing,surviving);
        commit(); verify(failing).clear(); verify(surviving).clear();
    }
}
