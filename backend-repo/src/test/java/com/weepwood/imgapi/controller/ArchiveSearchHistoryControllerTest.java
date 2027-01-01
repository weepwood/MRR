package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.dto.req.ArchiveSearchHistoryRequest;
import com.weepwood.imgapi.entity.ArchiveSearchHistory;
import com.weepwood.imgapi.mapper.ArchiveSearchHistoryMapper;
import com.weepwood.imgapi.service.ArchiveSearchHistoryService;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ArchiveSearchHistoryControllerTest {
    private final ArchiveSearchHistoryMapper mapper = mock(ArchiveSearchHistoryMapper.class);
    private final ArchiveSearchHistoryController controller = new ArchiveSearchHistoryController(new ArchiveSearchHistoryService(mapper));

    @AfterEach void clearIdentity() { AuthContext.clear(); }

    @Test void legacyClientIdentityFieldsCannotReplaceServerIdentity() {
        var session = new AuthSession();
        session.setId(7L);
        AuthContext.setCurrentUser(session);
        var request = JsonMapper.builder().build().readValue("""
                {"id":999,"userId":999,"bah":"SYNTHETIC-ONLY","success":true,"createdAt":"2026-01-01T00:00:00"}
                """, ArchiveSearchHistoryRequest.class);
        doAnswer(invocation -> {
            ArchiveSearchHistory history = invocation.getArgument(0);
            assertNull(history.getId());
            assertEquals(7L, history.getUserId());
            history.setId(123L);
            return 1;
        }).when(mapper).insert(any());
        var result = controller.create(request);
        assertEquals(200, result.getCode());
        assertEquals(123L, result.getData().id());
        assertEquals(7L, result.getData().userId());
        assertEquals("SYNTHETIC-ONLY", result.getData().bah());
    }

    @Test void historicalRawFailureDetailsAreNotReturnedOrMutated() {
        var session = new AuthSession();
        session.setId(7L);
        AuthContext.setCurrentUser(session);
        var failed = new ArchiveSearchHistory();
        failed.setId(1L);
        failed.setUserId(7L);
        failed.setFailureReason("SYNTHETIC LEGACY DETAIL");
        failed.setFavorite(true);
        var successful = new ArchiveSearchHistory();
        successful.setId(2L);
        successful.setUserId(7L);
        successful.setSuccess(true);
        successful.setFailureReason("SYNTHETIC STALE DETAIL");
        when(mapper.findByUserId(7L)).thenReturn(java.util.List.of(failed, successful));
        var result = controller.list(null, null, null).getData();
        assertEquals("查询失败", result.get(0).failureReason());
        assertEquals("", result.get(1).failureReason());
        assertEquals(1L, result.get(0).id());
        assertTrue(result.get(0).favorite());
        assertEquals("SYNTHETIC LEGACY DETAIL", failed.getFailureReason());
        assertEquals("SYNTHETIC STALE DETAIL", successful.getFailureReason());
        verify(mapper).findByUserId(7L);
        verifyNoMoreInteractions(mapper);
    }

    @Test void pagedRequestUsesAuthenticatedOwnerAndRejectsIncompleteCursor() {
        var session = new AuthSession();
        session.setId(7L);
        AuthContext.setCurrentUser(session);
        var at = java.time.LocalDateTime.of(2026, 1, 1, 0, 0);
        assertEquals(200, controller.list(100, at, 9L).getCode());
        verify(mapper).findPageByUserId(7L, 100, at, 9L);
        assertNotEquals(200, controller.list(100, at, null).getCode());
        assertNotEquals(200, controller.list(null, at, 9L).getCode());
        assertNotEquals(200, controller.list(101, null, null).getCode());
        verifyNoMoreInteractions(mapper);
    }

    @Test void httpCursorPreservesMicrosecondsAndExistingArrayContract() throws Exception {
        var session = new AuthSession();
        session.setId(7L);
        AuthContext.setCurrentUser(session);
        var at = java.time.LocalDateTime.parse("2026-12-01T12:00:00.123456");
        var row = new ArchiveSearchHistory();
        row.setId(8L);
        row.setUserId(7L);
        row.setBah("SYNTHETIC-ONLY");
        row.setSearchedAt(at);
        when(mapper.findPageByUserId(7L, 100, at, 9L)).thenReturn(java.util.List.of(row));
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(get("/api/v1/archive-search-history").param("limit", "100")
                        .param("beforeSearchedAt", "2026-12-01T12:00:00.123456").param("beforeId", "9"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].id").value(8))
                .andExpect(jsonPath("$.data[0].searchedAt").value("2026-12-01T12:00:00.123456"));
        verify(mapper).findPageByUserId(7L, 100, at, 9L);
    }

    @Test void unauthenticatedAccessNeverReachesMapper() {
        assertThrows(IllegalStateException.class, () -> controller.list(null, null, null));
        verifyNoInteractions(mapper);
    }
}
