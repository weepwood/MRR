package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.common.ArchiveDelivery;
import com.weepwood.imgapi.audit.ExportTransferAudit;
import com.weepwood.imgapi.annotation.AuthenticatedOnly;
import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.req.ArchiveExportJobRequest;
import com.weepwood.imgapi.dto.resp.ArchiveExportJobResponse;
import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.service.ArchiveExportJobService;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.utils.HttpByteRange;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1/archive-exports/jobs")
@Tag(name = "Archive Export Jobs", description = "超大病案 ZIP/PDF 异步导出任务")
@RequirePermissions({"record:read"})
public class ArchiveExportJobController {

    private static final int BUFFER_SIZE = 64 * 1024;
    private static final String PRIVATE_NO_STORE = "private, no-store, max-age=0";

    private final ArchiveExportJobService jobService;
    private final DeploymentReadinessService readinessService;

    public ArchiveExportJobController(
            ArchiveExportJobService jobService,
            DeploymentReadinessService readinessService
    ) {
        this.jobService = jobService;
        this.readinessService = readinessService;
    }

    @Operation(summary = "创建异步导出任务")
    @PostMapping
    @AuthenticatedOnly
    public Result<ArchiveExportJobResponse> create(
            @RequestBody ArchiveExportJobRequest request,
            HttpServletRequest servletRequest) {
        AuthSession session = session(servletRequest);
        String format = request == null || request.getFormat() == null
                ? ""
                : request.getFormat().trim().toUpperCase(Locale.ROOT);
        if ("ZIP".equals(format)) {
            requirePermission(session, "record:download");
        } else if ("PDF".equals(format)) {
            requirePermission(session, "record:pdf:export");
        }
        return Result.success(jobService.create(session, request));
    }

    @Operation(summary = "查询异步导出任务")
    @GetMapping("/{id}")
    public Result<ArchiveExportJobResponse> get(
            @PathVariable String id,
            HttpServletRequest request) {
        AuthSession session = session(request);
        ArchiveExportJob job = jobService.requireOwned(session, id);
        requireJobPermission(session, job);
        return Result.success(ArchiveExportJobResponse.from(job));
    }

    @Operation(summary = "取消异步导出任务")
    @PostMapping("/{id}/cancel")
    @AuthenticatedOnly
    public Result<ArchiveExportJobResponse> cancel(
            @PathVariable String id,
            HttpServletRequest request) {
        AuthSession session = session(request);
        ArchiveExportJob job = jobService.requireOwned(session, id);
        requireJobPermission(session, job);
        return Result.success(jobService.cancel(session, id));
    }

    @Operation(summary = "下载异步导出文件，支持单区间 Range")
    @GetMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> download(
            @PathVariable String id,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletRequest request) throws Exception {
        AuthSession session = session(request);
        ArchiveExportJob job = jobService.requireOwned(session, id);
        requireJobPermission(session, job);
        MediaType contentType = "PDF".equals(job.getFormat())
                ? MediaType.APPLICATION_PDF : MediaType.APPLICATION_OCTET_STREAM;
        String disposition = ContentDisposition.attachment()
                .filename(job.getFileName(), StandardCharsets.UTF_8).build().toString();
        String etag = job.getSha256() == null || job.getSha256().isBlank()
                ? null : "\"" + job.getSha256() + "\"";
        String ifRange = request.getHeader(HttpHeaders.IF_RANGE);
        if (ifRange != null && (etag == null || !etag.equals(ifRange.trim()))) rangeHeader = null;

        var lease = jobService.openDownload(session, id);
        boolean handedOff = false;
        try {
            long total = lease.length();
            HttpByteRange range = null;
            if (rangeHeader != null && !rangeHeader.isBlank()) {
                try {
                    range = HttpByteRange.parse(rangeHeader, total);
                } catch (IllegalArgumentException exception) {
                    return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                            .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                            .header(HttpHeaders.CONTENT_RANGE, "bytes */" + total)
                            .<StreamingResponseBody>build();
                }
            }
            long offset = range == null ? 0 : range.start();
            long length = range == null ? total : range.length();
            var builder = baseHeaders(range == null ? ResponseEntity.ok()
                    : ResponseEntity.status(HttpStatus.PARTIAL_CONTENT), disposition, job, etag);
            if (range != null) builder.header(HttpHeaders.CONTENT_RANGE,
                    "bytes " + range.start() + "-" + range.end() + "/" + total);
            // HEAD 只核对表示和区间，不进入异步传输，也不计为下载尝试。
            if ("HEAD".equalsIgnoreCase(request.getMethod())) {
                return builder.contentType(contentType).contentLength(length).build();
            }
            var count = readinessService.isReadOnly() ? ExportTransferAudit.Count.READ_ONLY
                    : jobService.recordDownloadAttempt(id) ? ExportTransferAudit.Count.RECORDED
                    : ExportTransferAudit.Count.UNCONFIRMED;
            var transfer = new ExportTransferAudit(request, job.getId(), offset, length, count);
            Runnable check = ArchiveDelivery.capture(request,
                    "PDF".equals(job.getFormat()) ? "record:pdf:export" : "record:download");
            StreamingResponseBody body = target -> {
                var output = ArchiveDelivery.checked(target, () -> {
                    check.run();
                    jobService.recheckDownload(session, job);
                });
                transfer.start();
                long started = System.nanoTime();
                try (lease) {
                    lease.seek(offset);
                    byte[] buffer = new byte[BUFFER_SIZE];
                    long remaining = length;
                    while (remaining > 0) {
                        int read = lease.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (read < 0) throw new java.io.EOFException("Export file changed during transfer");
                        output.write(buffer, 0, read);
                        transfer.wrote(read);
                        if (remaining == length && read > 0) lease.recordFirstWrite();
                        remaining -= read;
                    }
                } finally {
                    lease.recordTransfer(started);
                }
                output.flush();
                transfer.finish();
            };
            var response = builder.contentType(contentType).contentLength(length)
                    .body(PendingImageStream.wrap(request, lease, body, () -> {}));
            handedOff = true;
            return response;
        } finally {
            if (!handedOff) lease.close();
        }
    }

    private ResponseEntity.BodyBuilder baseHeaders(
            ResponseEntity.BodyBuilder builder,
            String disposition,
            ArchiveExportJob job,
            String etag) {
        builder.header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Archive-SHA256", job.getSha256() == null ? "" : job.getSha256());
        if (etag != null) {
            builder.header(HttpHeaders.ETAG, etag);
        }
        return builder;
    }

    private AuthSession session(HttpServletRequest request) {
        AuthSession session = (AuthSession) request.getAttribute(
                AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE);
        if (session == null) {
            throw new BusinessException(401, "请先登录");
        }
        return session;
    }

    private void requireJobPermission(AuthSession session, ArchiveExportJob job) {
        requirePermission(session, "PDF".equals(job.getFormat())
                ? "record:pdf:export"
                : "record:download");
    }

    private void requirePermission(AuthSession session, String permission) {
        if (!session.hasPermission(permission)) {
            throw new BusinessException(403, "没有病案导出权限");
        }
    }
}
