package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.ArchiveDelivery;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.req.BatchDownloadRequest;
import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.dto.resp.CursorPageResult;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.utils.PaginationUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.List;

@RestController
@RequestMapping("/api/v1/scan")
@Tag(name = "Scan Management", description = "病案扫描记录管理接口")
@RequirePermissions({"record:read"})
public class ScanController {

    private static final Logger logger = LoggerFactory.getLogger(ScanController.class);
    private static final int MAX_LEGACY_QUERY_LIMIT = 1000;
    private static final int MAX_BATCH_DOWNLOAD_COUNT = 200;

    private final ScanService scanService;
    private final ArchiveExportService archiveExportService;

    public ScanController(ScanService scanService, ArchiveExportService archiveExportService) {
        this.scanService = scanService;
        this.archiveExportService = archiveExportService;
    }

    @Operation(summary = "创建新的扫描记录")
    @PostMapping
    @RequirePermissions({"record:edit"})
    public Result<Scan> create(@Valid @RequestBody ScanRequest request) {
        Scan scan = new Scan(
                null,
                request.getBrxh(),
                request.getBah(),
                request.getSjh(),
                request.getFilename(),
                request.getBtype(),
                request.getPages(),
                request.getOpenerNo(),
                null,
                request.getUploadFlag(),
                request.getFolder()
        );

        Scan created = scanService.create(scan);
        return created == null ? Result.fail("创建扫描记录失败") : Result.success(created);
    }

    @Operation(summary = "根据 ID 删除扫描记录")
    @DeleteMapping("/{id}")
    @RequirePermissions({"record:edit"})
    public Result<String> deleteById(
            @PathVariable
            @Parameter(description = "扫描记录 ID", example = "1")
            Integer id) {
        if (id == null) {
            return Result.fail("ID 不能为空");
        }
        return scanService.softDeleteById(id)
                ? Result.success("删除成功")
                : Result.fail("删除失败，记录不存在");
    }

    @Operation(summary = "更新扫描记录")
    @PutMapping("/{id}")
    @RequirePermissions({"record:edit"})
    public Result<Scan> update(
            @PathVariable
            @Parameter(description = "扫描记录 ID", example = "1")
            Integer id,
            @Valid @RequestBody ScanRequest request) {
        if (id == null) {
            return Result.fail("ID 不能为空");
        }

        Scan scan = new Scan(
                id,
                request.getBrxh(),
                request.getBah(),
                request.getSjh(),
                request.getFilename(),
                request.getBtype(),
                request.getPages(),
                request.getOpenerNo(),
                null,
                request.getUploadFlag(),
                request.getFolder()
        );
        Scan updated = scanService.update(scan);
        return updated == null ? Result.fail("更新失败，记录不存在") : Result.success(updated);
    }

    /**
     * 兼容旧客户端的有限查询。SQL 在数据库端最多返回 1000 条，不再加载全表后截断。
     */
    @Deprecated
    @Operation(summary = "获取扫描记录（兼容接口，最多 1000 条；建议使用 /cursor）")
    @GetMapping
    public Result<List<Scan>> findAll() {
        logger.warn("兼容 findAll 接口被调用，建议改用 /api/v1/scan/cursor");
        return Result.success(scanService.findAll(MAX_LEGACY_QUERY_LIMIT));
    }

    @Operation(summary = "按 ID 游标分页查询扫描记录")
    @GetMapping("/cursor")
    public Result<CursorPageResult<Scan>> findAfterId(
            @RequestParam(defaultValue = "0") Integer afterId,
            @RequestParam(defaultValue = "100") int size) {
        return Result.success(scanService.findAfterId(afterId, size));
    }

    @PostMapping("/cursor/condition")
    @RequirePermissions({"record:read"})
    @Operation(summary = "按 ID 游标查询；legacyContains=true 保留旧模糊语义，不执行同步总数统计")
    public Result<CursorPageResult<Scan>> findByConditionAfterId(@RequestBody ScanRequest request,
            @RequestParam(defaultValue="0") Integer afterId, @RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="false") boolean legacyContains) {
        return Result.success(legacyContains ? scanService.findLegacyConditionAfterId(request, afterId, size)
                : scanService.findByConditionAfterId(request, afterId, size));
    }

    @Operation(summary = "根据 ID 查询扫描记录")
    @GetMapping("/{id}")
    public Result<Scan> findById(
            @PathVariable
            @Parameter(description = "扫描记录 ID", example = "1")
            Integer id) {
        if (id == null) {
            return Result.fail("ID 不能为空");
        }
        Scan scan = scanService.findById(id);
        return scan == null ? Result.fail("未找到该扫描记录") : Result.success(scan);
    }

    @Operation(summary = "根据病案号查询扫描记录")
    @GetMapping("/bah/{bah}")
    public Result<List<Scan>> findByBah(
            @PathVariable
            @Parameter(description = "病案号", example = "00789508")
            String bah) {
        if (bah == null || bah.isEmpty()) {
            return Result.fail("病案号不能为空");
        }
        return Result.success(scanService.findByBah(bah));
    }

    @Operation(summary = "根据病人序号查询扫描记录")
    @GetMapping("/brxh/{brxh}")
    public Result<List<Scan>> findByBrxh(
            @PathVariable
            @Parameter(description = "病人序号", example = "605746")
            String brxh) {
        if (brxh == null || brxh.isEmpty()) {
            return Result.fail("病人序号不能为空");
        }
        return Result.success(scanService.findByBrxh(brxh));
    }

    @Operation(summary = "分页查询所有扫描记录")
    @GetMapping("/page")
    public Result<PageResult<Scan>> findAllWithPagination(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        long offset = validatedLegacyOffset(page, size);
        List<Scan> scans = scanService.findAllWithPagination(page, size);
        long total = totalForLegacyPage(scans, new ScanRequest(), offset, size);
        return Result.success(PageResult.of(scans, total, page, size));
    }

    /**
     * 兼容旧客户端的有限条件查询。新页面应使用 /page/condition。
     */
    @Deprecated
    @Operation(summary = "根据条件查询扫描记录（兼容接口，最多 1000 条）")
    @PostMapping("/condition")
    @RequirePermissions({"record:read"})
    public Result<List<Scan>> findByCondition(@RequestBody ScanRequest request) {
        logger.warn("兼容 condition 接口被调用，建议改用 /api/v1/scan/page/condition");
        return Result.success(scanService.findByCondition(request, MAX_LEGACY_QUERY_LIMIT));
    }

    @Operation(summary = "根据条件分页查询扫描记录")
    @PostMapping("/page/condition")
    @RequirePermissions({"record:read"})
    public Result<PageResult<Scan>> findByConditionWithPagination(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestBody ScanRequest request) {
        long offset = validatedLegacyOffset(page, size);
        List<Scan> scans = scanService.findByConditionWithPagination(request, page, size);
        long total = totalForLegacyPage(scans, request, offset, size);
        return Result.success(PageResult.of(scans, total, page, size));
    }

    private long validatedLegacyOffset(int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        long offset = (page - 1L) * size;
        // The existing service/mapper accepts an int offset. Reject instead
        // of wrapping around to an unrelated page or a negative SQL OFFSET.
        if (offset > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("分页偏移量超出范围，请使用游标分页");
        }
        return offset;
    }

    /**
     * A short first page or a nonempty short later page establishes the exact
     * total in that SELECT's snapshot. Full pages and empty later pages do not.
     */
    private long totalForLegacyPage(List<Scan> scans, ScanRequest request, long offset, int size) {
        return scans.size() < size && (offset == 0 || !scans.isEmpty())
                ? offset + scans.size()
                : scanService.countByCondition(request);
    }

    @Operation(summary = "批量下载病案图片（ZIP，流式传输）")
    @PostMapping("/batch-download")
    @RequirePermissions({"record:download"})
    public ResponseEntity<StreamingResponseBody> batchDownload(@RequestBody BatchDownloadRequest request) {
        if (request == null || request.getIds() == null || request.getIds().isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        if (request.getIds().size() > MAX_BATCH_DOWNLOAD_COUNT) {
            return ResponseEntity.badRequest().build();
        }

        ArchiveExportService.BatchZipExport export = archiveExportService.prepareBatch(request.getIds());
        if (export.itemCount() == 0) {
            return ResponseEntity.badRequest().build();
        }

        Runnable recheck = ArchiveDelivery.capture("record:download");
        StreamingResponseBody body = outputStream ->
                archiveExportService.writeBatchZip(export, ArchiveDelivery.checked(outputStream, recheck));
        String fileName = "scan-batch-" + System.currentTimeMillis() + ".zip";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.EXPIRES, "0")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(body);
    }
}
