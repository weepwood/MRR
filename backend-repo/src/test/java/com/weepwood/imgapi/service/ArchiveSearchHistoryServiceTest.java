package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.ArchiveSearchHistoryRequest;
import com.weepwood.imgapi.entity.ArchiveSearchHistory;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ArchiveSearchHistoryMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArchiveSearchHistoryServiceTest {
    private final ArchiveSearchHistoryMapper mapper = mock(ArchiveSearchHistoryMapper.class);
    private final ArchiveSearchHistoryService service = new ArchiveSearchHistoryService(mapper);

    private void successfulInsert() {
        when(mapper.insert(any())).thenAnswer(call -> {
            call.<ArchiveSearchHistory>getArgument(0).setId(91L);
            return 1;
        });
    }

    @Test void unconfirmedInsertCannotReturnSuccess() {
        var request = new ArchiveSearchHistoryRequest();
        request.setBah("SYNTHETIC-ONLY");
        when(mapper.insert(any())).thenReturn(0, 1);
        assertThrows(BusinessException.class, () -> service.create(7L, request));
        assertThrows(BusinessException.class, () -> service.create(7L, request));
    }

    @Test void rejectsBlankRecordWithoutWriting() {
        var request = new ArchiveSearchHistoryRequest();
        request.setBah("  ");
        assertThrows(IllegalArgumentException.class, () -> service.create(7L, request));
        verifyNoInteractions(mapper);
    }

    @Test void normalizesCountsAndUsesAuthenticatedOwner() {
        successfulInsert();
        var request = new ArchiveSearchHistoryRequest();
        request.setBah("SYNTHETIC-ONLY");
        request.setSuccess(true);
        request.setImageCount(-1);
        request.setQueryCount(-2);
        var before = LocalDateTime.now();
        service.create(7L, request);
        var captured = ArgumentCaptor.forClass(ArchiveSearchHistory.class);
        verify(mapper).insert(captured.capture());
        var history = captured.getValue();
        assertEquals(91L, history.getId());
        assertEquals(7L, history.getUserId());
        assertEquals(0, history.getImageCount());
        assertEquals(1, history.getQueryCount());
        assertFalse(history.getSearchedAt().isBefore(before));
    }

    @Test void failedSearchHasZeroQueryCountAndPreservesExplicitTime() {
        successfulInsert();
        var request = new ArchiveSearchHistoryRequest();
        request.setSjh("SYNTHETIC-ONLY");
        request.setQueryCount(999);
        request.setSearchedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        var result = service.create(7L, request);
        assertEquals(0, result.getQueryCount());
        assertEquals(request.getSearchedAt(), result.getSearchedAt());
    }

    @Test void storesOnlyFixedFailureStatusRegardlessOfClientText() {
        successfulInsert();
        var request = new ArchiveSearchHistoryRequest();
        request.setBah("SYNTHETIC-ONLY");
        request.setFailureReason("SYNTHETIC INTERNAL DETAIL");
        var failed = service.create(7L, request);
        assertEquals("查询失败", failed.getFailureReason());
        request.setSuccess(true);
        var successful = service.create(7L, request);
        assertEquals("", successful.getFailureReason());
        var captured = ArgumentCaptor.forClass(ArchiveSearchHistory.class);
        verify(mapper, times(2)).insert(captured.capture());
        assertEquals(List.of("查询失败", ""), captured.getAllValues().stream()
                .map(ArchiveSearchHistory::getFailureReason).toList());
    }

    @Test void favoritesAndListingAreScopedToAuthenticatedOwner() {
        when(mapper.findByUserId(7L)).thenReturn(List.of());
        assertTrue(service.list(7L).isEmpty());
        assertFalse(service.updateFavorite(7L, 9L, true));
        verify(mapper).updateFavorite(9L, 7L, true);
    }

    @Test void pagedListingRejectsInvalidLimitsAndCursorBeforeReading() {
        var at = LocalDateTime.of(2026, 1, 1, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> service.listPage(7L, 0, null, null));
        assertThrows(IllegalArgumentException.class, () -> service.listPage(7L, 101, null, null));
        assertThrows(IllegalArgumentException.class, () -> service.listPage(7L, null, at, 1L));
        assertThrows(IllegalArgumentException.class, () -> service.listPage(7L, 100, null, 1L));
        assertThrows(IllegalArgumentException.class, () -> service.listPage(7L, 100, at, 0L));
        assertThrows(IllegalStateException.class, () -> service.listPage(null, 100, null, null));
        verifyNoInteractions(mapper);
        service.listPage(7L, 100, null, null);
        verify(mapper).findPageByUserId(7L, 100, null, null);
    }

    @Test void missingIdentityNeverReachesMapper() {
        assertThrows(IllegalStateException.class, () -> service.list(null));
        assertThrows(IllegalStateException.class, () -> service.updateFavorite(null, 9L, true));
        verifyNoInteractions(mapper);
    }
}
