package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.OssController;
import com.weepwood.imgapi.dto.req.MigrationJobRequest;
import com.weepwood.imgapi.dto.req.MigrationRetryRequest;
import com.weepwood.imgapi.dto.req.OssUploadRequest;
import com.weepwood.imgapi.dto.resp.MigrationReadinessDTO;
import com.weepwood.imgapi.dto.resp.MigrationStatisticsDTO;
import com.weepwood.imgapi.dto.resp.OssBrowserPageDTO;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.MigrationArchiveRecord;
import com.weepwood.imgapi.dto.resp.OssUploadResult;
import com.weepwood.imgapi.dto.resp.OssUploadResult.Outcome;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.service.MigrationService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import com.weepwood.imgapi.config.ImageDeliveryProperties;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OssController OSS 迁移管理测试")
class OssControllerTest {

    @Mock
    private MigrationService migrationService;
    @Mock
    private OssService ossService;

    @Spy
    private ImageDeliveryProperties deliveryProperties = new ImageDeliveryProperties();

    @InjectMocks
    private OssController controller;

    @Test
    void browserFailuresDoNotExposeStorageDiagnostics() {
        when(ossService.browseObjects("prefix", "next", 10))
                .thenThrow(new IllegalArgumentException("private"), new RuntimeException("private"));
        when(ossService.generateBrowserPresignedUrl("key"))
                .thenThrow(new IllegalStateException("private"), new RuntimeException("private"));
        assertThat(controller.browseOssFiles("prefix", "next", 10).getMessage()).isEqualTo("OSS 浏览参数或服务状态无效");
        assertThat(controller.browseOssFiles("prefix", "next", 10).getMessage()).isEqualTo("读取 OSS 目录失败");
        assertThat(controller.getBrowserOssUrl("key").getMessage()).isEqualTo("OSS 浏览参数或服务状态无效");
        assertThat(controller.getBrowserOssUrl("key").getMessage()).isEqualTo("获取 OSS 文件地址失败");
    }

    @Test
    void pendingLimitIsBoundedBeforeQueryAndMatchesResponse() {
        var row = new com.weepwood.imgapi.entity.Scan();
        row.setFilename("test.jpg");
        when(migrationService.getPendingMigrations(1000, "folder")).thenReturn(List.of(row));
        var result = controller.getPendingMigrations(Integer.MAX_VALUE, "folder").getData();
        assertThat(result).containsEntry("limit", 1000).containsEntry("total", 1);
        var copy = (com.weepwood.imgapi.entity.Scan) ((List<?>) result.get("list")).getFirst();
        assertThat(copy).isNotSameAs(row);
        assertThat(copy.getFilename()).isEqualTo("test.jpg");
        assertThat(controller.getPendingMigrations(-10, null).getData()).containsEntry("limit", 1);
        verify(migrationService).getPendingMigrations(1, null);
    }

    @Test
    void everyJobTransitionRedactsDiagnosticAndScope() {
        when(migrationService.getMigrationJob(8L)).thenReturn(privateJob());
        when(migrationService.pauseMigrationJob(8L)).thenReturn(privateJob());
        when(migrationService.resumeMigrationJob(8L)).thenReturn(privateJob());
        when(migrationService.cancelMigrationJob(8L)).thenReturn(privateJob());
        for (var result : List.of(controller.getMigrationJob(8L), controller.pauseMigrationJob(8L),
                controller.resumeMigrationJob(8L), controller.cancelMigrationJob(8L))) {
            assertThat(result.getData().getId()).isEqualTo(8L);
            assertThat(result.getData().getScopeValue()).isEqualTo("[SCOPE OMITTED]");
            assertThat(result.getData().getErrorMessage()).isEqualTo("迁移诊断已保护，请按任务ID核对");
        }
    }

    private MigrationJob privateJob() {
        var job = new MigrationJob();
        job.setId(8L);
        job.setScopeValue("private-scope");
        job.setErrorMessage("private-error");
        return job;
    }

    @Test
    void invalidRequestsAndRefusedMigrationOperationsDoNotReportSuccess() {
        assertThat(controller.upload(null).getMessage()).isEqualTo("scanIds 不能为空");
        assertThat(controller.uploadByBah(" ", null).getMessage()).isEqualTo("病案号不能为空");
        var request = new OssUploadRequest();
        request.setScanIds(List.of(31));
        when(migrationService.uploadSingleScan(31)).thenThrow(new IllegalArgumentException("无效影像"));
        when(migrationService.uploadByBah("123", null)).thenThrow(new IllegalStateException("已暂停"));
        when(migrationService.createMigrationJob(null)).thenThrow(new IllegalStateException("队列已满"));
        when(migrationService.retryFailedScans(null)).thenThrow(new IllegalArgumentException("需指定失败项"));
        assertThat(controller.upload(request).getMessage()).isEqualTo("无效影像");
        assertThat(controller.uploadByBah(" 123 ", null).getMessage()).isEqualTo("已暂停");
        assertThat(controller.createMigrationJob(null).getMessage()).isEqualTo("队列已满");
        assertThat(controller.retryFailedScans(null).getMessage()).isEqualTo("需指定失败项");
    }

    @Test
    void missingObjectAndSignerFailureRemainDistinctAndPrivate() {
        when(migrationService.getOssSignedUrl(42)).thenReturn(null)
                .thenThrow(new IllegalStateException("private-signature"));
        assertThat(controller.getOssUrl(42).getMessage()).isEqualTo("该记录未迁移到 OSS");
        assertThat(controller.getOssUrl(42).getMessage()).isEqualTo("获取 OSS URL 失败");
    }

    @Test
    void browseAndSignKeepTheRequestedKeyAndCursor() {
        var page = org.mockito.Mockito.mock(OssBrowserPageDTO.class);
        when(ossService.browseObjects("in/", "next", 17)).thenReturn(page);
        when(ossService.generateBrowserPresignedUrl("in/a.png")).thenReturn("https://example.invalid/view");
        assertThat(controller.browseOssFiles("in/", "next", 17).getData()).isSameAs(page);
        assertThat(controller.getBrowserOssUrl("in/a.png").getData())
                .containsExactlyInAnyOrderEntriesOf(Map.of("key", "in/a.png", "ossUrl", "https://example.invalid/view"));
    }

    @Test
    void bothNewAndListedJobsProtectPrivateFields() {
        var request = new MigrationJobRequest();
        var list = PageResult.of(List.of(privateJob()), 1L, 1, 10);
        when(migrationService.createMigrationJob(request)).thenReturn(privateJob());
        when(migrationService.listMigrationJobs(1, 10)).thenReturn(list);
        var created = controller.createMigrationJob(request);
        assertThat(created.getMessage()).isEqualTo("迁移任务已创建");
        for (var job : List.of(created.getData(), controller.listMigrationJobs(1, 10).getData().getList().getFirst())) {
            assertThat(job.getId()).isEqualTo(8L);
            assertThat(job.getScopeValue()).isEqualTo("[SCOPE OMITTED]");
            assertThat(job.getErrorMessage()).doesNotContain("private-error");
        }
    }

    @Test
    void historyAndPendingRequestsPreserveFilterAndCursorBoundaries() {
        var page = PageResult.<MigrationArchiveRecord>of(List.of(), 0L, 2, 15);
        var folders = List.<Map<String, Object>>of(Map.of("count", 7));
        var stats = org.mockito.Mockito.mock(MigrationStatisticsDTO.class);
        when(migrationService.listArchiveHistory("FAILED", "A", 2, 15)).thenReturn(page);
        when(migrationService.getStatistics()).thenReturn(stats);
        when(migrationService.getPendingFolders()).thenReturn(folders);
        when(migrationService.archiveHistorySummary()).thenReturn(Map.of("pending", 7));
        when(migrationService.nextArchiveCandidates()).thenReturn(folders);
        when(migrationService.archiveUnmigratedImages(9L, 10, 5)).thenReturn(Map.of("next", 11));
        assertThat(controller.archiveHistory("FAILED", "A", 2, 15).getData()).isSameAs(page);
        assertThat(controller.getMigrationStatistics().getData()).isSameAs(stats);
        assertThat(controller.getPendingFolders().getData()).isEqualTo(folders);
        assertThat(controller.archiveHistorySummary().getData()).containsEntry("pending", 7);
        assertThat(controller.nextArchiveCandidates().getData()).isEqualTo(folders);
        assertThat(controller.archiveUnmigrated(9L, 10, 5).getData()).containsEntry("next", 11);
    }

    @Test
    void missingOrIncompatibleJobsDoNotReturnSuccess() {
        when(migrationService.pauseMigrationJob(3L)).thenThrow(new IllegalStateException("无法暂停"));
        when(migrationService.resumeMigrationJob(3L)).thenThrow(new IllegalStateException("无法恢复"));
        assertThat(controller.getMigrationJob(3L).getMessage()).isEqualTo("任务不存在");
        assertThat(controller.cancelMigrationJob(3L).getMessage()).isEqualTo("任务不存在");
        assertThat(controller.pauseMigrationJob(3L).getMessage()).isEqualTo("无法暂停");
        assertThat(controller.resumeMigrationJob(3L).getMessage()).isEqualTo("无法恢复");
        assertThat(controller.createMigrationJob(null).getMessage()).isEqualTo("当前范围没有可迁移文件");
    }

    @Test
    void archiveUploadRoutesShareManagePermissionAndForwardExactlyOneScope() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .addInterceptors(new AuthorizationInterceptor()).build();
        var actor = new AuthSession();
        actor.setUsername("synthetic-operator");
        actor.setRoleCode("OPERATOR");
        String legacy = "/api/v1/oss/upload/bah/731542";
        String scoped = "/api/v1/oss/upload/archive/v2/bah/10000000";
        for (String route : List.of(legacy, scoped)) {
            var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(route);
            assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).isEqualTo(401);
            actor.setPermissions(List.of("record:read"));
            request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor);
            assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).isEqualTo(403);
        }
        org.mockito.Mockito.verifyNoInteractions(migrationService, ossService);
        actor.setPermissions(List.of("record:manage"));
        for (String route : List.of(legacy, scoped)) {
            var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(route)
                    .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor);
            if (route.equals(scoped)) {
                request.contentType("application/json").content("""
                        {"sjh":"077001234"}
                        """);
            }
            assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).isEqualTo(200);
        }
        verify(migrationService).uploadByBah("731542", null);
        verify(migrationService).uploadByBah("10000000", "077001234");
        org.mockito.Mockito.verifyNoMoreInteractions(migrationService, ossService);
    }

    @Test
    void wholeArchivePassesShelfWithoutAddingItToResponse() {
        when(migrationService.uploadByBah("10000000", "077001234")).thenReturn(List.of());
        var result = controller.uploadByBah("10000000", new OssController.ArchiveUploadScope("077001234"));
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).doesNotContainKey("sjh");
        verify(migrationService).uploadByBah("10000000", "077001234");
    }

    @Test
    void archiveHistoryAndSummaryRequireRecordRead() throws Exception {
        var authorization = new AuthorizationInterceptor();
        var handlers = Map.of(
                "/migration/archives", OssController.class.getMethod("archiveHistory",
                        String.class, String.class, int.class, int.class),
                "/migration/archives/summary", OssController.class.getMethod("archiveHistorySummary"));
        for (var entry : handlers.entrySet()) {
            var handler = new HandlerMethod(controller, entry.getValue());
            var request = new MockHttpServletRequest("GET", "/api/v1/oss" + entry.getKey());
            var denied = new MockHttpServletResponse();
            assertThat(authorization.preHandle(request, denied, handler)).isFalse();
            assertThat(denied.getStatus()).isEqualTo(401);
            var actor = new AuthSession();
            actor.setUsername("synthetic-operator");
            actor.setRoleCode("OPERATOR");
            actor.setPermissions(List.of("search:read"));
            request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor);
            var forbidden = new MockHttpServletResponse();
            assertThat(authorization.preHandle(request, forbidden, handler)).isFalse();
            assertThat(forbidden.getStatus()).isEqualTo(403);
            actor.setPermissions(List.of("record:read"));
            assertThat(authorization.preHandle(request, new MockHttpServletResponse(), handler)).isTrue();
        }
        org.mockito.Mockito.verifyNoInteractions(migrationService, ossService);
    }

    @Test void rawDeleteRejectsAllObjectsBeforeRemoteCall() {
        var actual=new OssController(migrationService,new com.weepwood.imgapi.service.impl.ManagedPrefixOssService(ossService),deliveryProperties);
        assertThat(actual.deleteOssFile("synthetic-unrelated.txt").getCode()).isEqualTo(403);
        assertThat(actual.deleteOssFile("medical-records/0012/file.jpg").getCode()).isEqualTo(403);
        org.mockito.Mockito.verifyNoInteractions(ossService);
    }

    @Test void gatewayArbitraryKeySigningIsDeniedBeforeStorageCall(){
        deliveryProperties.setMode(ImageDeliveryProperties.Mode.GATEWAY);
        assertThat(controller.getBrowserOssUrl("SYNTHETIC_PRIVATE_KEY").getCode()).isEqualTo(409);
        org.mockito.Mockito.verifyNoInteractions(ossService);
    }
    @Test
    void gatewayMigrationLogsNeverReturnHistoricalObjectKeyOrIssueSignature() {
        deliveryProperties.setMode(ImageDeliveryProperties.Mode.GATEWAY);
        var row=new com.weepwood.imgapi.entity.ImageMigrationLog();
        row.setScanId(1);row.setMigrationStatus("success");row.setOssUrl("SYNTHETIC_HISTORICAL_OBJECT_KEY");
        row.setLocalPath("SYNTHETIC_PRIVATE_PATH");row.setErrorMessage("SYNTHETIC_PRIVATE_ERROR");
        when(migrationService.getMigrationLogs("success",1,20)).thenReturn(List.of(row));
        when(migrationService.countMigrationLogs("success")).thenReturn(1L);
        var result=controller.getMigrationLogs("success",1,20).getData().getList().getFirst();
        assertThat(result.getOssUrl()).isNull();
        assertThat(result.getLocalPath()).isEqualTo("[SOURCE OMITTED]");
        assertThat(result.getErrorMessage()).doesNotContain("SYNTHETIC_PRIVATE");
        verify(migrationService,org.mockito.Mockito.never()).enrichWithPresignedUrl(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void gatewayModeDoesNotIssueLegacyScanSignedUrl() {
        deliveryProperties.setMode(ImageDeliveryProperties.Mode.GATEWAY);
        assertThat(controller.getOssUrl(1).getCode()).isEqualTo(409);
        org.mockito.Mockito.verifyNoInteractions(migrationService, ossService);
    }

    @Test
    void directModeRetainsLegacyScanSignedUrlContract() {
        when(migrationService.getOssSignedUrl(1)).thenReturn("https://signed.example/image");
        var result = controller.getOssUrl(1);
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).containsEntry("ossUrl", "https://signed.example/image");
    }

    @Test
    @DisplayName("真实失败重置Handler保持无会话401、只读403和管理权限放行")
    void retryEndpointRetainsPermissionBoundary() throws Exception {
        HandlerMethod handler = new HandlerMethod(controller,
                OssController.class.getMethod("retryFailedScans", MigrationRetryRequest.class));
        AuthorizationInterceptor authorization = new AuthorizationInterceptor();
        MockHttpServletRequest anonymous = new MockHttpServletRequest("POST", "/api/v1/oss/migration/retry");
        MockHttpServletResponse denied = new MockHttpServletResponse();
        assertThat(authorization.preHandle(anonymous, denied, handler)).isFalse();
        assertThat(denied.getStatus()).isEqualTo(401);

        AuthSession session = new AuthSession();
        session.setUsername("synthetic-operator");
        session.setRoleCode("OPERATOR");
        session.setPermissions(List.of("record:read"));
        MockHttpServletRequest readonly = new MockHttpServletRequest("POST", "/api/v1/oss/migration/retry");
        readonly.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
        MockHttpServletResponse forbidden = new MockHttpServletResponse();
        assertThat(authorization.preHandle(readonly, forbidden, handler)).isFalse();
        assertThat(forbidden.getStatus()).isEqualTo(403);

        session.setPermissions(List.of("record:manage"));
        assertThat(authorization.preHandle(readonly, new MockHttpServletResponse(), handler)).isTrue();
        org.mockito.Mockito.verifyNoInteractions(migrationService, ossService);
    }

    @Test
    @DisplayName("手工上传限制为 500 条")
    void limitsManualUploadSize() {
        OssUploadRequest request = new OssUploadRequest();
        request.setScanIds(java.util.stream.IntStream.rangeClosed(1, 501).boxed().toList());

        Result<Map<String, Object>> result = controller.upload(request);

        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("500");
    }

    @Test
    @DisplayName("手工上传未确认跳过、等待重试均不计成功")
    void aggregatesManualUploadResult() {
        when(migrationService.uploadSingleScan(anyInt())).thenReturn(
                new OssUploadResult(1, "success", null),
                new OssUploadResult(2, "skipped", null),
                new OssUploadResult(3, "retry_wait", "timeout")
        );
        OssUploadRequest request = new OssUploadRequest();
        request.setScanIds(List.of(1, 2, 3));

        Result<Map<String, Object>> result = controller.upload(request);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).containsEntry("success", 1L).containsEntry("confirmed", 1L);
        assertThat(result.getData()).containsEntry("deferred", 2L).containsEntry("failed", 0L);
    }

    @Test
    void aggregateUsesMachineOutcomesEvenWhenUrlsAreSuppressed() {
        var rows = List.of(
                new OssUploadResult(1, "success", null, Outcome.WRITTEN),
                new OssUploadResult(2, "success", null, Outcome.REUSED),
                new OssUploadResult(3, "skipped", "same", Outcome.REGISTERED),
                new OssUploadResult(4, "skipped", "same", Outcome.DEFERRED),
                new OssUploadResult(5, "failed", "same", Outcome.STALE),
                new OssUploadResult(6, "failed", "same"),
                new OssUploadResult(7, "waiting_sjh", "same"));
        rows.get(2).setOssUrl("synthetic-key");
        org.mockito.Mockito.doReturn(true).when(deliveryProperties).isGateway();
        when(migrationService.uploadByBah("731542", null)).thenReturn(rows);
        var result = controller.uploadByBah("731542", null);
        assertThat(rows.get(2).getOssUrl()).isNull();
        assertThat(result.getData()).containsEntry("total", 7).containsEntry("success", 3L)
                .containsEntry("written", 1L).containsEntry("reused", 1L).containsEntry("registered", 1L)
                .containsEntry("confirmed", 0L).containsEntry("deferred", 2L)
                .containsEntry("failed", 1L).containsEntry("waitingSjh", 1L);
    }

    @Test
    @DisplayName("迁移前检查限制抽样数量并透传结果")
    void returnsReadiness() {
        MigrationReadinessDTO readiness = new MigrationReadinessDTO();
        readiness.setReady(true);
        when(migrationService.getReadiness(5000)).thenReturn(readiness);

        Result<MigrationReadinessDTO> result = controller.getMigrationReadiness(5000);

        assertThat(result.getData().isReady()).isTrue();
        verify(migrationService).getReadiness(5000);
    }

    @Test
    @DisplayName("创建任务时返回已存在的活动任务")
    void returnsReusedJob() {
        MigrationJob job = new MigrationJob();
        job.setId(9L);
        job.setReused(true);
        when(migrationService.createMigrationJob(org.mockito.ArgumentMatchers.any(MigrationJobRequest.class)))
                .thenReturn(job);

        Result<MigrationJob> result = controller.createMigrationJob(new MigrationJobRequest());

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).contains("已有迁移任务");
        assertThat(result.getData().getId()).isEqualTo(9L);
    }

    @Test
    @DisplayName("安全取消不存在的任务返回失败")
    void cancelMissingJob() {
        when(migrationService.cancelMigrationJob(99L)).thenReturn(null);

        Result<MigrationJob> result = controller.cancelMigrationJob(99L);

        assertThat(result.getCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("重置失败记录返回更新数量")
    void retriesFailedScans() {
        MigrationRetryRequest request = new MigrationRetryRequest();
        request.setScanIds(List.of(1, 2));
        when(migrationService.retryFailedScans(List.of(1, 2))).thenReturn(2);

        Result<Map<String, Object>> result = controller.retryFailedScans(request);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).containsEntry("updated", 2);
    }
}
