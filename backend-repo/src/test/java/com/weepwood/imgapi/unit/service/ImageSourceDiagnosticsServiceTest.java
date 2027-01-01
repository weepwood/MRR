package com.weepwood.imgapi.unit.service;

import com.sun.net.httpserver.HttpServer;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.storage.ArchiveImageSource;
import com.weepwood.imgapi.storage.ArchiveImageSourceResolver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import com.weepwood.imgapi.mapper.ImageContentMapper;
import com.weepwood.imgapi.storage.ResolvedImageStorage;
import com.weepwood.imgapi.service.ImageSourceDiagnosticsService;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.ScanService;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;

class ImageSourceDiagnosticsServiceTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {302, 204, 206, 200, 401, 403, 404, 410, 408, 504, 429})
    void directProbeRejectsRedirectAndPartialOrAbsentContent(int status) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger redirected = new AtomicInteger();
        server.createContext("/image", exchange -> {
            if (status == 302) exchange.getResponseHeaders().set("Location", "/target");
            if (status == 200) exchange.getResponseHeaders().set("Content-Range", "bytes 0-1/20");
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            redirected.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            Scan scan = new Scan();
            scan.setId(1);
            scan.setUploadFlag(1);
            ScanService scans = mock(ScanService.class);
            ImageUrlService urls = mock(ImageUrlService.class);
            ImageContentMapper mapper = mock(ImageContentMapper.class);
            when(mapper.findActiveById(1)).thenReturn(scan);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/image";
            when(urls.buildImageUrl(scan)).thenReturn(url);
            when(urls.buildPreferredImageUrl(scan)).thenReturn(url);
            when(urls.getEffectiveImageSource()).thenReturn("local");
            var service = new ImageSourceDiagnosticsService(scans, urls, mock(OssService.class), mapper, mock(ResolvedImageStorage.class));
            Map<String, Object> report;
            try { report = service.diagnose(null, null, 1); }
            finally { service.shutdown(); }
            assertThat(redirected.get()).isZero();
            String category = switch (status) {
                case 401, 403 -> "ACCESS_DENIED";
                case 404, 410 -> "NOT_FOUND";
                case 408, 504 -> "TIMEOUT";
                case 429 -> "SOURCE_BUSY";
                case 302 -> "REDIRECT_REJECTED";
                default -> "HTTP_ERROR";
            };
            assertThat(((Map<?, ?>) step(report, "LOCAL_SOURCE").get("details")).get("error"))
                    .isEqualTo(category);
            assertThat(step(report, "LOCAL_SOURCE")).containsEntry("success", false);
            assertThat(step(report, "FINAL_SELECTION")).containsEntry("success", false);
            assertThat(report.toString()).doesNotContain(url);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void gatewayUsesActualOrderedSourcesWithoutDirectUrlOrSigningAndRedactsFailures() throws Exception {
        Scan scan = new Scan();
        scan.setId(1);
        scan.setUploadFlag(1);
        scan.setSourceType("AUTO");
        scan.setSourceRef("synthetic-private-key");
        scan.setSourceNode("synthetic-private-node");
        scan.setMigrationStatus("synthetic-private-status");
        PathDO path = PathDO.fromScan(scan);
        ImageContentMapper mapper = mock(ImageContentMapper.class);
        when(mapper.findActiveById(1)).thenReturn(scan);
        ImageUrlService urls = mock(ImageUrlService.class);
        when(urls.isGatewayDelivery()).thenReturn(true);
        OssService signing = mock(OssService.class);
        ArchiveImageSource oss = mock(ArchiveImageSource.class);
        ArchiveImageSource nginx = mock(ArchiveImageSource.class);
        when(oss.supports(path)).thenReturn(true);
        when(nginx.supports(path)).thenReturn(true);
        when(oss.describeSource(path)).thenReturn("OSS");
        when(nginx.describeSource(path)).thenReturn("NGINX");
        when(oss.open(path)).thenThrow(new IOException("synthetic-private-error",
                new HttpTimeoutException("synthetic-private-timeout")));
        AtomicBoolean closed = new AtomicBoolean();
        when(nginx.open(path)).thenReturn(new ByteArrayInputStream(new byte[]{1}) {
            @Override public void close() {
                closed.set(true);
            }
        });
        var storage = new ResolvedImageStorage(new ArchiveImageSourceResolver(List.of(oss, nginx)), new SimpleMeterRegistry());
        var service = new ImageSourceDiagnosticsService(mock(ScanService.class), urls, signing, mapper, storage);
        var report = service.diagnose(null, null, 1);

        assertThat(report).containsEntry("selectedSource", "NGINX")
                .containsEntry("fallbackReason", "CONTROLLED_SOURCE_FALLBACK")
                .containsEntry("selectedUrl", "");
        assertThat(step(report, "GATEWAY_SOURCE_OSS").toString()).contains("TIMEOUT");
        assertThat(step(report, "GATEWAY_SOURCE_NGINX")).containsEntry("success", true);
        assertThat(step(report, "FINAL_SELECTION")).containsEntry("success", true);
        assertThat(report.toString()).doesNotContain("synthetic-private");
        assertThat(closed).isTrue();
        verify(urls, never()).buildImageUrl(scan);
        verify(urls, never()).buildPreferredImageUrl(scan);
        verifyNoInteractions(signing);
    }

    @Test
    void deletedOrMissingImageNeverTriggersSourceProbe() {
        ImageContentMapper mapper = mock(ImageContentMapper.class);
        ResolvedImageStorage storage = mock(ResolvedImageStorage.class);
        ImageUrlService urls = mock(ImageUrlService.class);
        OssService signing = mock(OssService.class);
        var service = new ImageSourceDiagnosticsService(mock(ScanService.class), urls, signing, mapper, storage);
        assertThat(service.diagnose(null, null, 1)).containsEntry("found", false);
        verify(mapper).findActiveById(1);
        verifyNoInteractions(storage, urls, signing);
    }

    @Test
    void archiveDiagnosisStopsWhenFreshRowIdentityOrLinkHasChanged() {
        ScanService scans = mock(ScanService.class);
        ImageContentMapper mapper = mock(ImageContentMapper.class);
        ImageUrlService urls = mock(ImageUrlService.class);
        OssService oss = mock(OssService.class);
        ResolvedImageStorage storage = mock(ResolvedImageStorage.class);
        Scan first = identityRow(1, 11L, "10000001", "20000001");
        when(scans.getImageListByCode("10000001","10000001","20000001","20000001")).thenReturn(List.of(first));
        when(mapper.findActiveById(1)).thenReturn(
                identityRow(1, 11L, "10000002", "20000001"),
                identityRow(1, 12L, "10000001", "20000001"),
                identityRow(2, 11L, "10000001", "20000001"));
        var service = new ImageSourceDiagnosticsService(scans, urls, oss, mapper, storage);
        try {
            for (int i=0;i<3;i++) {
                var report=service.diagnose("10000001","20000001",null);
                assertThat(report).containsEntry("found",false);
                assertThat(step(report,"ARCHIVE_LOOKUP")).containsEntry("success",false);
            }
            verifyNoInteractions(urls,oss,storage);
        } finally { service.shutdown(); }
    }

    @Test
    void explicitImageIdAndArchiveSelectorsMustAgreeBeforeProbe() {
        ImageContentMapper mapper = mock(ImageContentMapper.class);
        ImageUrlService urls = mock(ImageUrlService.class);
        OssService oss = mock(OssService.class);
        ResolvedImageStorage storage = mock(ResolvedImageStorage.class);
        when(mapper.findActiveById(1)).thenReturn(identityRow(1,11L,"10000002","20000001"));
        var service=new ImageSourceDiagnosticsService(mock(ScanService.class),urls,oss,mapper,storage);
        try {
            var report=service.diagnose("10000001","20000001",1);
            assertThat(report).containsEntry("found",false);
            assertThat(step(report,"IMAGE_LOOKUP")).containsEntry("success",false);
            verifyNoInteractions(urls,oss,storage);
        } finally { service.shutdown(); }
    }

    @Test
    void byIdLookupNeverProbesAnUnexpectedReturnedId() {
        ImageContentMapper mapper=mock(ImageContentMapper.class);
        ImageUrlService urls=mock(ImageUrlService.class);
        OssService oss=mock(OssService.class);
        ResolvedImageStorage storage=mock(ResolvedImageStorage.class);
        when(mapper.findActiveById(1)).thenReturn(identityRow(2,11L,"123","123"));
        var service=new ImageSourceDiagnosticsService(mock(ScanService.class),urls,oss,mapper,storage);
        try {
            assertThat(service.diagnose(null,null,1)).containsEntry("found",false);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->service.verifyContent(1))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            verifyNoInteractions(urls,oss,storage);
        } finally { service.shutdown(); }
    }

    @Test
    void archiveConflictIsReportedWithoutProbingAnImage() {
        ScanService scans = mock(ScanService.class);
        ImageContentMapper mapper = mock(ImageContentMapper.class);
        ImageUrlService urls = mock(ImageUrlService.class);
        OssService oss = mock(OssService.class);
        ResolvedImageStorage storage = mock(ResolvedImageStorage.class);
        when(scans.getImageListByCode("123", "123", "", ""))
                .thenThrow(new BusinessException(409, "synthetic conflicting encounter"));
        var service = new ImageSourceDiagnosticsService(scans, urls, oss, mapper, storage);
        try {
            var report = service.diagnose("123", null, null);
            assertThat(report).containsEntry("found", false);
            assertThat(step(report, "ARCHIVE_LOOKUP")).containsEntry("success", false);
            verifyNoInteractions(mapper, urls, oss, storage);
        } finally {
            service.shutdown();
        }
    }

    @Test
    void incompleteIdentityAndInvalidIdsStopBeforeAnyLookup() {
        var scans = mock(ScanService.class);
        var urls = mock(ImageUrlService.class);
        var oss = mock(OssService.class);
        var mapper = mock(ImageContentMapper.class);
        var storage = mock(ResolvedImageStorage.class);
        var service = new ImageSourceDiagnosticsService(scans, urls, oss, mapper, storage);
        try {
            for (Integer id : new Integer[]{null, 0, -1}) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.verifyContent(id))
                        .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                        .hasMessage("请输入有效图片 ID");
            }
            assertThat(step(service.diagnose(null, null, null), "INPUT_VALIDATE")).containsEntry("success", false);
            assertThat(step(service.diagnose("10000000", null, null), "ARCHIVE_RULE")).containsEntry("success", false);
            verifyNoInteractions(scans, urls, oss, mapper, storage);
        } finally { service.shutdown(); }
    }

    @Test
    void boundedVerificationReportsOnlySingleImageOutcomeWithoutDigest() {
        var scan = identityRow(7, 2L, "123", "234");
        scan.setChecksumMd5("private-baseline");
        var mapper = mock(ImageContentMapper.class);
        var storage = mock(ResolvedImageStorage.class);
        when(mapper.findActiveById(7)).thenReturn(scan);
        when(storage.verifyContent(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("private-baseline")))
                .thenReturn(new ResolvedImageStorage.ContentVerification("MISMATCH", 8192L, "private-digest"));
        var service = new ImageSourceDiagnosticsService(mock(ScanService.class), mock(ImageUrlService.class),
                mock(OssService.class), mapper, storage);
        try {
            var report = service.verifyContent(7);
            assertThat(report).containsEntry("scope", "SINGLE_IMAGE_BOUNDED").containsEntry("imageId", 7)
                    .containsEntry("status", "MISMATCH").containsEntry("bytesRead", 8192L)
                    .containsOnlyKeys("scope", "imageId", "status", "bytesRead", "checkedAt");
            assertThat(report.toString()).doesNotContain("private-");
        } finally { service.shutdown(); }
    }

    @Test
    void objectSelectionRequiresPositiveProbeAndNeverReturnsTheKeyOrSignedAddress() {
        var scan = identityRow(8, 2L, "123", "234");
        scan.setOssUrl("private-key");
        var mapper = mock(ImageContentMapper.class);
        var urls = mock(ImageUrlService.class);
        var oss = mock(OssService.class);
        when(mapper.findActiveById(8)).thenReturn(scan);
        when(urls.getEffectiveImageSource()).thenReturn("oss");
        when(urls.buildPreferredImageUrl(scan)).thenReturn("private-signed", "private-signed", "");
        when(oss.doesObjectExist("private-key")).thenReturn(true, false)
                .thenThrow(new IllegalStateException("private-internal"));
        var service = new ImageSourceDiagnosticsService(mock(ScanService.class), urls, oss, mapper, mock(ResolvedImageStorage.class));
        try {
            var reachable = service.diagnose(null, null, 8);
            var absent = service.diagnose(null, null, 8);
            var failed = service.diagnose(null, null, 8);
            assertThat(reachable).containsEntry("selectedSource", "OSS");
            assertThat(step(reachable, "FINAL_SELECTION")).containsEntry("success", true);
            assertThat(step(absent, "FINAL_SELECTION")).containsEntry("success", false);
            assertThat(failed).containsEntry("selectedSource", "NONE");
            assertThat(step(failed, "OSS_SOURCE").toString()).contains("SOURCE_UNAVAILABLE");
            for (var report : List.of(reachable, absent, failed)) {
                assertThat(report).containsEntry("selectedUrl", "");
                assertThat(report.toString()).doesNotContain("private-");
            }
        } finally { service.shutdown(); }
    }

    private static Scan identityRow(int id,Long archiveId,String bah,String sjh) {
        var scan=new Scan();
        scan.setId(id); scan.setArchiveId(archiveId); scan.setBah(bah); scan.setSjh(sjh);
        scan.setUploadFlag(1);
        return scan;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> step(Map<String, Object> report, String code) {
        return ((List<Map<String, Object>>) report.get("steps")).stream()
                .filter(step -> code.equals(step.get("code"))).findFirst().orElseThrow();
    }
}
