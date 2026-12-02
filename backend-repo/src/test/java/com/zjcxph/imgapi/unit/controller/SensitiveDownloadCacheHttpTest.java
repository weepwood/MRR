package com.zjcxph.imgapi.unit.controller;

import com.zjcxph.imgapi.common.AuthSession;
import com.zjcxph.imgapi.controller.ImageAuditExportController;
import com.zjcxph.imgapi.controller.ImageController;
import com.zjcxph.imgapi.controller.ScanController;
import com.zjcxph.imgapi.entity.PathDO;
import com.zjcxph.imgapi.interceptors.AuthorizationInterceptor;
import com.zjcxph.imgapi.service.ArchiveAccessService;
import com.zjcxph.imgapi.service.ArchiveExportService;
import com.zjcxph.imgapi.service.ImageContentService;
import com.zjcxph.imgapi.service.ImageUrlService;
import com.zjcxph.imgapi.service.LogService;
import com.zjcxph.imgapi.service.ScanService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class SensitiveDownloadCacheHttpTest {
    private static final String SESSION = AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE;
    private static final byte[] ZIP_BYTES = "synthetic-zip-content".getBytes(StandardCharsets.UTF_8);

    @Mock private ScanService scanService;
    @Mock private ArchiveExportService exportService;
    @Mock private ImageContentService imageContentService;
    @Mock private ImageUrlService imageUrlService;
    @Mock private ArchiveAccessService archiveAccessService;
    @Mock private LogService logService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var image = new ImageController(scanService, exportService, imageContentService, imageUrlService, archiveAccessService);
        var scan = new ScanController(scanService, exportService);
        var audit = new ImageAuditExportController(logService);
        mvc = MockMvcBuilders.standaloneSetup(image, scan, audit)
                .addInterceptors(new AuthorizationInterceptor())
                .build();
    }

    private AuthSession session(String... permissions) {
        var session = new AuthSession();
        session.setUsername("synthetic-user");
        session.setRoleCode("DOCTOR");
        session.setPermissions(List.of(permissions));
        return session;
    }

    private ArchiveExportService.BatchZipExport export() {
        return new ArchiveExportService.BatchZipExport(List.of(new PathDO("synthetic", "image.png", "synthetic", "123")));
    }

    private void assertPrivateDownload(MockHttpServletRequestBuilder requestBuilder, byte[] expected) throws Exception {
        MvcResult initial = mvc.perform(requestBuilder)
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string(HttpHeaders.EXPIRES, "0"))
                .andReturn();
        mvc.perform(asyncDispatch(initial))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string(HttpHeaders.EXPIRES, "0"))
                .andExpect(content().bytes(expected));
    }

    @Test
    void archiveZipHasPrivateHeadersBeforeAndAfterStreaming() throws Exception {
        var export = export();
        when(exportService.prepareArchive("123", "")).thenReturn(export);
        doAnswer(invocation -> {
            ((java.io.OutputStream) invocation.getArgument(1)).write(ZIP_BYTES);
            return null;
        }).when(exportService).writeBatchZip(eq(export), any());
        assertPrivateDownload(get("/api/v1/img/download/123").requestAttr(SESSION, session("record:download")), ZIP_BYTES);
    }

    @Test
    void batchZipHasPrivateHeadersBeforeAndAfterStreaming() throws Exception {
        var export = export();
        when(exportService.prepareBatch(List.of("1"))).thenReturn(export);
        doAnswer(invocation -> {
            ((java.io.OutputStream) invocation.getArgument(1)).write(ZIP_BYTES);
            return null;
        }).when(exportService).writeBatchZip(eq(export), any());
        assertPrivateDownload(post("/api/v1/scan/batch-download")
                .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[\"1\"]}")
                .requestAttr(SESSION, session("record:download")), ZIP_BYTES);
    }

    @Test
    void auditCsvHasPrivateHeadersBeforeAndAfterStreaming() throws Exception {
        when(logService.searchImageAuditLogs(null, null, null, null, null, null, null, 1, 200)).thenReturn(List.of());
        byte[] csv = ("\ufeff访问时间,用户,病案号,上架号,身份证号,访问动作,客户端IP,请求URI,状态码,耗时毫秒,Request ID"
                + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        assertPrivateDownload(get("/api/v1/logs/audit/images/export").requestAttr(SESSION, session("log:read")), csv);
    }

    @Test
    void unauthenticatedAndUnauthorizedRequestsDoNotReachDownloadServices() throws Exception {
        for (MockHttpServletRequestBuilder builder : List.of(
                get("/api/v1/img/download/123"),
                post("/api/v1/scan/batch-download").contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[\"1\"]}"),
                get("/api/v1/logs/audit/images/export"))) {
            mvc.perform(builder).andExpect(status().isUnauthorized());
            mvc.perform(builder.requestAttr(SESSION, session())).andExpect(status().isForbidden());
        }
        verifyNoInteractions(exportService, logService);
    }

    @Test
    void emptyBatchIsRejectedBeforePreparingAnExport() throws Exception {
        mvc.perform(post("/api/v1/scan/batch-download")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[]}")
                        .requestAttr(SESSION, session("record:download")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(exportService);
    }

    @Test
    void streamingFailureDoesNotRemovePrivateHeaders() throws Exception {
        var export = export();
        when(exportService.prepareArchive("123", "")).thenReturn(export);
        doAnswer(invocation -> {
            throw new java.io.IOException("synthetic stream failure");
        }).when(exportService).writeBatchZip(eq(export), any());
        MvcResult initial = mvc.perform(get("/api/v1/img/download/123")
                        .requestAttr(SESSION, session("record:download")))
                .andExpect(request().asyncStarted())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string(HttpHeaders.EXPIRES, "0"))
                .andReturn();
        assertThatThrownBy(() -> mvc.perform(asyncDispatch(initial)))
                .isInstanceOf(java.io.IOException.class)
                .hasMessage("synthetic stream failure");
        assertThat(initial.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("private, no-store");
    }
}
