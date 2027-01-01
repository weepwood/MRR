package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.resp.NginxBrowserPageDTO;
import com.weepwood.imgapi.service.NginxBrowserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Nginx 静态资源只读文件浏览器。
 */
@RestController
@RequestMapping("/api/v1/nginx-browser")
@Tag(name = "Nginx Browser", description = "Nginx 静态资源目录与文件只读浏览接口")
@RequirePermissions({"record:read"})
public class NginxBrowserController {

    private static final Logger logger = LoggerFactory.getLogger(NginxBrowserController.class);

    /**
     * 只有这些类型允许浏览器内联渲染；其余（HTML、SVG、XML 等可携带脚本的类型）一律降级为
     * 附件下载并使用 application/octet-stream，避免同源下把上游静态目录里的文件当页面执行。
     */
    private static final Set<String> INLINE_SAFE_MEDIA_TYPES = Set.of(
            "image/jpeg", "image/png", "image/gif", "image/webp", "image/bmp", "image/tiff",
            "application/pdf", "text/plain"
    );

    private final NginxBrowserService nginxBrowserService;

    public NginxBrowserController(NginxBrowserService nginxBrowserService) {
        this.nginxBrowserService = nginxBrowserService;
    }

    @Operation(summary = "获取已配置的 Nginx 图片服务器")
    @GetMapping("/servers")
    public Result<List<NginxBrowserPageDTO.Server>> listServers() {
        try {
            return Result.success(nginxBrowserService.listServers());
        } catch (IllegalStateException exception) {
            return Result.fail(exception.getMessage());
        }
    }

    @Operation(summary = "浏览 Nginx 静态资源目录")
    @GetMapping
    public Result<NginxBrowserPageDTO> browse(
            @RequestParam(defaultValue = "default") String server,
            @RequestParam(defaultValue = "") String path,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "200") int limit
    ) {
        try {
            return Result.success(nginxBrowserService.browse(server, path, offset, limit));
        } catch (IllegalArgumentException | IllegalStateException | NginxBrowserService.NginxBrowserException exception) {
            return Result.fail(exception.getMessage());
        } catch (Exception exception) {
            logger.error("浏览 Nginx 目录失败：server={}, path={}", server, path, exception);
            return Result.fail("读取 Nginx 目录失败");
        }
    }

    @Operation(summary = "代理读取 Nginx 静态文件")
    @GetMapping("/file")
    public ResponseEntity<StreamingResponseBody> openFile(
            @RequestParam(defaultValue = "default") String server,
            @RequestParam String path,
            jakarta.servlet.http.HttpServletRequest request
    ) {
        InputStream pending = null;
        boolean handedOff = false;
        try {
            NginxBrowserService.RemoteFile remoteFile = nginxBrowserService.openFile(server, path);
            InputStream upstream = remoteFile.inputStream();
            pending = upstream;
            MediaType upstreamType = parseMediaType(remoteFile.contentType());
            boolean inlineSafe = INLINE_SAFE_MEDIA_TYPES.contains(
                    (upstreamType.getType() + "/" + upstreamType.getSubtype()).toLowerCase(java.util.Locale.ROOT));
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(inlineSafe ? upstreamType : MediaType.APPLICATION_OCTET_STREAM);
            headers.setContentDisposition((inlineSafe ? ContentDisposition.inline() : ContentDisposition.attachment())
                    .filename(remoteFile.fileName(), StandardCharsets.UTF_8)
                    .build());
            // 病案影像可能经过共享终端与中间代理：禁止缓存，并禁止浏览器按内容猜测类型。
            headers.setCacheControl("private, no-store");
            headers.setPragma("no-cache");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Referrer-Policy", "no-referrer");
            if (remoteFile.contentLength() >= 0) {
                headers.setContentLength(remoteFile.contentLength());
            }
            if (remoteFile.etag() != null && !remoteFile.etag().isBlank()) {
                headers.set(HttpHeaders.ETAG, remoteFile.etag());
            }
            if (remoteFile.lastModified() != null && !remoteFile.lastModified().isBlank()) {
                headers.set(HttpHeaders.LAST_MODIFIED, remoteFile.lastModified());
            }

            StreamingResponseBody body = output -> {
                try (upstream) {
                    upstream.transferTo(output);
                }
            };
            // PendingImageStream owns abandonment (including registration failure) from here.
            handedOff = true;
            return new ResponseEntity<>(PendingImageStream.wrap(request, upstream, body, () -> {}), headers, HttpStatus.OK);
        } catch (IllegalArgumentException exception) {
            return error(HttpStatus.BAD_REQUEST, exception.getMessage());
        } catch (IllegalStateException exception) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage());
        } catch (NginxBrowserService.NginxBrowserException exception) {
            logger.warn("读取 Nginx 文件失败：server={}, path={}, reason={}", server, path, exception.getMessage());
            return error(HttpStatus.BAD_GATEWAY, exception.getMessage());
        } catch (Exception exception) {
            logger.error("代理读取 Nginx 文件失败：server={}, path={}", server, path, exception);
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "读取 Nginx 文件失败");
        } finally {
            if (!handedOff && pending != null) {
                try { pending.close(); }
                catch (Exception failure) {
                    logger.warn("Nginx pending stream close failed: errorType={}", failure.getClass().getSimpleName());
                }
            }
        }
    }

    private ResponseEntity<StreamingResponseBody> error(HttpStatus status, String message) {
        byte[] bytes = (message == null || message.isBlank() ? status.getReasonPhrase() : message)
                .getBytes(StandardCharsets.UTF_8);
        StreamingResponseBody body = output -> output.write(bytes);
        return ResponseEntity.status(status)
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff")
                .contentLength(bytes.length)
                .body(body);
    }

    private MediaType parseMediaType(String value) {
        try {
            return value == null || value.isBlank()
                    ? MediaType.APPLICATION_OCTET_STREAM
                    : MediaType.parseMediaType(value);
        } catch (IllegalArgumentException exception) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }
}
