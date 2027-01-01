package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.config.ImageDeliveryProperties;
import com.weepwood.imgapi.dto.req.MigrationJobRequest;
import com.weepwood.imgapi.dto.req.MigrationRetryRequest;
import com.weepwood.imgapi.dto.req.OssUploadRequest;
import com.weepwood.imgapi.dto.resp.MigrationReadinessDTO;
import com.weepwood.imgapi.dto.resp.MigrationStatisticsDTO;
import com.weepwood.imgapi.dto.resp.OssBrowserPageDTO;
import com.weepwood.imgapi.dto.resp.OssUploadResult;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.ImageMigrationLog;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.MigrationService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.utils.PaginationUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/oss")
@Tag(name = "OSS Management", description = "OSS 图片上传与迁移管理接口")
@RequirePermissions({"record:read"})
public class OssController {

    private static final Logger logger = LoggerFactory.getLogger(OssController.class);
    private static final int MAX_MANUAL_UPLOAD_SIZE = 500;
    private static final int MAX_PENDING_LIMIT = 1_000;

    private final MigrationService migrationService;
    private final OssService ossService;
    private final ImageDeliveryProperties deliveryProperties;

    public OssController(MigrationService migrationService, OssService ossService, ImageDeliveryProperties deliveryProperties) {
        this.migrationService = migrationService;
        this.ossService = ossService;
        this.deliveryProperties = deliveryProperties;
    }

    @Operation(summary = "按 Scan ID 批量上传图片到 OSS")
    @PostMapping("/upload")
    @RequirePermissions({"record:manage"})
    public Result<Map<String, Object>> upload(@RequestBody OssUploadRequest request) {
        if (request == null || request.getScanIds() == null || request.getScanIds().isEmpty()) {
            return Result.fail("scanIds 不能为空");
        }
        if (request.getScanIds().size() > MAX_MANUAL_UPLOAD_SIZE) {
            return Result.fail("单次手工上传最多 " + MAX_MANUAL_UPLOAD_SIZE + " 条记录，请使用迁移任务");
        }

        try {
            List<OssUploadResult> results = new ArrayList<>();
            for (Integer scanId : request.getScanIds()) {
                OssUploadResult result=migrationService.uploadSingleScan(scanId);
                if(deliveryProperties.isGateway())result.setOssUrl(null);
                results.add(result);
            }
            return Result.success(uploadSummary(results)).message("上传完成");
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    public record ArchiveUploadScope(String sjh) {}

    @Operation(summary = "按唯一病案上传图片到 OSS，高位病案号须同时提供上架号")
    // The scoped UI must never reach a legacy BAH-only handler that ignores the request body.
    @PostMapping({"/upload/archive/v2/bah/{bah}", "/upload/bah/{bah}"})
    @RequirePermissions({"record:manage"})
    public Result<Map<String, Object>> uploadByBah(
            @PathVariable
            @Parameter(description = "病案号", example = "00789508")
            String bah,
            @RequestBody(required = false) ArchiveUploadScope scope) {
        if (bah == null || bah.isBlank()) {
            return Result.fail("病案号不能为空");
        }
        try {
            List<OssUploadResult> results = migrationService.uploadByBah(bah.trim(), scope == null ? null : scope.sjh());
            if(deliveryProperties.isGateway())results.forEach(result->result.setOssUrl(null));
            Map<String, Object> response = uploadSummary(results);
            response.put("bah", bah.trim());
            return Result.success(response).message("上传完成");
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    @Operation(summary = "获取指定 Scan 的 OSS 签名 URL")
    @GetMapping("/url/{scanId}")
    public Result<Map<String, Object>> getOssUrl(
            @PathVariable
            @Parameter(description = "扫描记录 ID", example = "1")
            Integer scanId) {
        if (deliveryProperties.isGateway()) {
            return Result.fail(409, "网关模式请使用影像地址接口获取受控访问地址");
        }
        try {
            String signedUrl = migrationService.getOssSignedUrl(scanId);
            if (signedUrl == null) {
                return Result.fail("该记录未迁移到 OSS");
            }
            Map<String, Object> response = new HashMap<>();
            response.put("scanId", scanId);
            response.put("ossUrl", signedUrl);
            return Result.success(response);
        } catch (Exception e) {
            logger.warn("获取 OSS URL 失败：scanId={}, errorType={}", scanId, e.getClass().getSimpleName());
            return Result.fail("获取 OSS URL 失败");
        }
    }

    @Operation(summary = "浏览 OSS 迁移文件目录")
    @GetMapping("/browser")
    @RequirePermissions({"record:manage"})
    public Result<OssBrowserPageDTO> browseOssFiles(
            @RequestParam(required = false) String prefix,
            @RequestParam(required = false) String continuationToken,
            @RequestParam(defaultValue = "200") int maxKeys) {
        try {
            return Result.success(ossService.browseObjects(prefix, continuationToken, maxKeys));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail("OSS 浏览参数或服务状态无效");
        } catch (Exception e) {
            logger.warn("浏览 OSS 文件失败：type={}",e.getClass().getSimpleName());
            return Result.fail("读取 OSS 目录失败");
        }
    }

    @Operation(summary = "获取 OSS 浏览器文件签名 URL")
    @GetMapping("/browser/url")
    @RequirePermissions({"record:manage"})
    public Result<Map<String, Object>> getBrowserOssUrl(@RequestParam String key) {
        if(deliveryProperties.isGateway())return Result.fail(409,"网关模式不允许按对象 Key 签发地址");
        try {
            String signedUrl = ossService.generateBrowserPresignedUrl(key);
            Map<String, Object> response = new HashMap<>();
            response.put("key", key);
            response.put("ossUrl", signedUrl);
            return Result.success(response);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail("OSS 浏览参数或服务状态无效");
        } catch (Exception e) {
            logger.warn("获取 OSS 浏览文件 URL 失败：type={}",e.getClass().getSimpleName());
            return Result.fail("获取 OSS 文件地址失败");
        }
    }

    @Operation(summary = "获取迁移统计信息")
    @GetMapping("/migration/statistics")
    public Result<MigrationStatisticsDTO> getMigrationStatistics() {
        return Result.success(migrationService.getStatistics());
    }

    @Operation(summary = "执行迁移前检查")
    @GetMapping("/migration/readiness")
    public Result<MigrationReadinessDTO> getMigrationReadiness(
            @RequestParam(defaultValue = "100") int sampleSize) {
        var readiness=migrationService.getReadiness(sampleSize);
        com.weepwood.imgapi.utils.MigrationLogPrivacy.sanitizeJob(readiness.getActiveJob());
        return Result.success(readiness);
    }

    @Operation(summary = "获取待迁移记录列表")
    @GetMapping("/migration/pending")
    public Result<Map<String, Object>> getPendingMigrations(
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String folder) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_PENDING_LIMIT));
        List<Scan> pending = migrationService.getPendingMigrations(safeLimit, folder);
        Map<String, Object> response = new HashMap<>();
        response.put("list", pending.stream().map(com.weepwood.imgapi.utils.MigrationLogPrivacy::migrationRecord).toList());
        response.put("total", pending.size());
        response.put("limit", safeLimit);
        return Result.success(response);
    }

    @Operation(summary = "获取待迁移文件夹列表")
    @GetMapping("/migration/pending-folders")
    public Result<List<Map<String, Object>>> getPendingFolders() {
        return Result.success(migrationService.getPendingFolders());
    }

    @Operation(summary = "获取迁移日志列表")
    @GetMapping("/migration/logs")
    public Result<PageResult<ImageMigrationLog>> getMigrationLogs(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PaginationUtils.validatePageParams(page, size);
        List<ImageMigrationLog> logs = migrationService.getMigrationLogs(status, page, size);
        long total = migrationService.countMigrationLogs(status);
        for (ImageMigrationLog log : logs) {
            com.weepwood.imgapi.utils.MigrationLogPrivacy.sanitize(log);
            if(deliveryProperties.isGateway()) log.setOssUrl(null);
            else migrationService.enrichWithPresignedUrl(log);
        }
        return Result.success(PageResult.of(logs, total, page, size));
    }

    @Operation(summary = "正式 OSS 对象删除已禁用")
    @DeleteMapping("/{ossKey}")
    @RequirePermissions({"record:manage"})
    public Result<String> deleteOssFile(@PathVariable String ossKey) {
        // Retain the legacy route but never delete an object that may have durable medical references.
        return Result.fail(403, "正式病案对象禁止通过应用删除");
    }

    @Operation(summary = "创建分阶段迁移任务")
    @PostMapping("/migration/jobs")
    @RequirePermissions({"record:manage"})
    public Result<MigrationJob> createMigrationJob(
            @RequestBody(required = false) MigrationJobRequest request) {
        try {
            MigrationJob job = migrationService.createMigrationJob(request);
            if (job == null) {
                return Result.fail("当前范围没有可迁移文件");
            }
            com.weepwood.imgapi.utils.MigrationLogPrivacy.sanitizeJob(job);
            if (Boolean.TRUE.equals(job.getReused())) {
                return Result.<MigrationJob>success("已有迁移任务正在运行，已返回现有任务").data(job);
            }
            logger.info("OSS migration job created: id={}, mode={}, total={}",
                    job.getId(), job.getMode(), job.getTotalCount());
            return Result.<MigrationJob>success("迁移任务已创建").data(job);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    @Operation(summary = "安全取消迁移任务")
    @PostMapping("/migration/jobs/{id}/cancel")
    @RequirePermissions({"record:manage"})
    public Result<MigrationJob> cancelMigrationJob(@PathVariable Long id) {
        MigrationJob job = migrationService.cancelMigrationJob(id);
        if (job == null) {
            return Result.fail("任务不存在");
        }
        com.weepwood.imgapi.utils.MigrationLogPrivacy.sanitizeJob(job);
        return Result.<MigrationJob>success("已提交安全取消请求").data(job);
    }

    @PostMapping("/migration/jobs/{id}/pause")
    @RequirePermissions({"record:manage"})
    public Result<MigrationJob> pauseMigrationJob(@PathVariable Long id) {
        try {var job=migrationService.pauseMigrationJob(id);com.weepwood.imgapi.utils.MigrationLogPrivacy.sanitizeJob(job);return Result.success(job);}
        catch(IllegalStateException e){return Result.fail(e.getMessage());}
    }

    @PostMapping("/migration/jobs/{id}/resume")
    @RequirePermissions({"record:manage"})
    public Result<MigrationJob> resumeMigrationJob(@PathVariable Long id) {
        try {var job=migrationService.resumeMigrationJob(id);com.weepwood.imgapi.utils.MigrationLogPrivacy.sanitizeJob(job);return Result.success(job);}
        catch(IllegalStateException e){return Result.fail(e.getMessage());}
    }

    @GetMapping("/migration/archives")
    @RequirePermissions({"record:read"})
    public Result<PageResult<com.weepwood.imgapi.entity.MigrationArchiveRecord>> archiveHistory(
        @RequestParam(required=false) String status,@RequestParam(required=false) String code,
        @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        PaginationUtils.validatePageParams(page,size);
        return Result.success(migrationService.listArchiveHistory(status,code,page,size));
    }

    @GetMapping("/migration/archives/summary")
    @RequirePermissions({"record:read"})
    public Result<Map<String,Object>> archiveHistorySummary(){return Result.success(migrationService.archiveHistorySummary());}

    @GetMapping("/migration/archives/next")
    @RequirePermissions({"record:read"})
    public Result<List<Map<String,Object>>> nextArchiveCandidates(){return Result.success(migrationService.nextArchiveCandidates());}

    @GetMapping("/migration/archives/{id}/unmigrated")
    @RequirePermissions({"record:read"})
    public Result<Map<String,Object>> archiveUnmigrated(@PathVariable long id,
        @RequestParam(defaultValue="0") int afterId,@RequestParam(defaultValue="20") int limit){
        return Result.success(migrationService.archiveUnmigratedImages(id,afterId,limit));
    }

    @Operation(summary = "重置失败记录为待迁移")
    @PostMapping("/migration/retry")
    @RequirePermissions({"record:manage"})
    public Result<Map<String, Object>> retryFailedScans(@RequestBody MigrationRetryRequest request) {
        try {
            int updated = migrationService.retryFailedScans(request == null ? null : request.getScanIds());
            return Result.success(Map.<String, Object>of("updated", updated))
                    .message("失败记录已重置，可重新创建试迁移或批次任务");
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    @Operation(summary = "获取迁移任务详情")
    @GetMapping("/migration/jobs/{id}")
    public Result<MigrationJob> getMigrationJob(@PathVariable Long id) {
        MigrationJob job = migrationService.getMigrationJob(id);
        if (job == null) {
            return Result.fail("任务不存在");
        }
        com.weepwood.imgapi.utils.MigrationLogPrivacy.sanitizeJob(job);
        return Result.success(job);
    }

    @Operation(summary = "分页查询迁移任务列表")
    @GetMapping("/migration/jobs")
    public Result<PageResult<MigrationJob>> listMigrationJobs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PaginationUtils.validatePageParams(page, size);
        var result=migrationService.listMigrationJobs(page,size);
        result.getList().forEach(com.weepwood.imgapi.utils.MigrationLogPrivacy::sanitizeJob);
        return Result.success(result);
    }

    private Map<String, Object> uploadSummary(List<OssUploadResult> results) {
        long written = 0, reused = 0, registered = 0, confirmed = 0;
        long deferred = 0, waitingSjhCount = 0, failedCount = 0;
        for (OssUploadResult result : results) {
            switch (result.getOutcome()) {
                case WRITTEN -> written++;
                case REUSED -> reused++;
                case REGISTERED -> registered++;
                case CONFIRMED -> confirmed++;
                case STALE, DEFERRED, RETRY_WAIT -> deferred++;
                case WAITING_SJH -> waitingSjhCount++;
                case FAILED -> failedCount++;
            }
        }
        Map<String, Object> response = new HashMap<>();
        response.put("results", results);
        response.put("total", results.size());
        response.put("success", written + reused + registered + confirmed);
        response.put("written", written);
        response.put("reused", reused);
        response.put("registered", registered);
        response.put("confirmed", confirmed);
        response.put("deferred", deferred);
        response.put("waitingSjh", waitingSjhCount);
        response.put("failed", failedCount);
        return response;
    }
}
