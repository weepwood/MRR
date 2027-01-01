package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.dto.req.ImageAuditExportQuery;
import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.service.LogService;
import com.weepwood.imgapi.service.importer.DataExchangeImportSupport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1/logs/audit/images")
@Tag(name = "Image Audit Export", description = "病案图片访问审计导出")
@RequirePermissions({"log:read"})
public class ImageAuditExportController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final LogService logService;

    public ImageAuditExportController(LogService logService) {
        this.logService = logService;
    }

    @Operation(summary = "导出病案图片访问审计 CSV")
    @GetMapping("/export")
    public ResponseEntity<StreamingResponseBody> export(
            @RequestParam(defaultValue = "all") String scope,
            @RequestParam(required = false) String value,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String clientIp,
            @RequestParam(required = false) String auditAction,
            @RequestParam(required = false) String responseStatus,
            @RequestParam(required = false) String startTime,
            @RequestParam(required = false) String endTime
    ) {
        String normalizedScope = scope == null ? "all" : scope.trim().toLowerCase(Locale.ROOT);
        String selected = normalize(value);
        if (!"all".equals(normalizedScope) && !"user".equals(normalizedScope) && !"target".equals(normalizedScope)) {
            throw new IllegalArgumentException("无效的审计导出范围");
        }
        if ("all".equals(normalizedScope)) {
            if (selected != null) throw new IllegalArgumentException("全部导出不能指定排行项");
        } else if (selected == null) {
            throw new IllegalArgumentException("请指定审计排行项");
        } else if ("target".equals(normalizedScope) && (selected.contains("[REDACTED]") || "search".equals(selected))) {
            throw new IllegalArgumentException("无法根据该标记唯一确定访问目标");
        }
        var filters = new ImageAuditExportQuery(normalize(keyword), normalize(username), normalize(clientIp),
                normalize(auditAction), normalize(responseStatus), normalize(startTime), normalize(endTime),
                "user".equals(normalizedScope) ? value : null, "target".equals(normalizedScope) ? selected : null);
        String fileName = "image-audit-" + normalizedScope + "-" + FILE_TIME.format(LocalDateTime.now()) + ".csv";

        StreamingResponseBody body = outputStream -> {
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8))) {
                writer.write('\ufeff');
                writer.write("访问时间,用户,病案号,上架号,身份证号,访问动作,客户端IP,请求URI,状态码,耗时毫秒,Request ID");
                writer.newLine();

                logService.streamImageAuditLogs(filters, log -> {
                    AuditIdentifiers identifiers = parseIdentifiers(log);
                    writer.write(csv(formatTime(log)) + ','
                            + csv(log.getUsername()) + ','
                            + csv(identifiers.bah()) + ','
                            + csv(identifiers.sjh()) + ','
                            + csv(identifiers.idCard()) + ','
                            + csv(log.getAuditDescription() != null ? log.getAuditDescription() : log.getAuditAction()) + ','
                            + csv(log.getClientIp()) + ','
                            + csv(log.getRequestUri()) + ','
                            + csv(log.getResponseStatus()) + ','
                            + csv(log.getExecuteTime()) + ','
                            + csv(log.getRequestId()));
                    writer.newLine();
                });
                writer.flush();
            }
        };

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + fileName)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.EXPIRES, "0")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(body);
    }

    private AuditIdentifiers parseIdentifiers(Log log) {
        // 保留旧版列顺序。只解释显式目标，禁止从请求正文或查询参数反推身份。
        String target = normalize(log.getAuditTarget());
        if (target == null || target.contains("hmac:") || target.contains("[REDACTED]") || "search".equalsIgnoreCase(target)) {
            return new AuditIdentifiers("", "", "");
        }
        if (target.startsWith("sjh:")) return new AuditIdentifiers("", target.substring(4), "");
        String[] parts = target.split(":", 2);
        return new AuditIdentifiers(parts[0], parts.length == 2 ? parts[1] : "", "");
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String formatTime(Log log) {
        if (log.getAccessTime() == null) {
            return "";
        }
        return LocalDateTime.ofInstant(log.getAccessTime().toInstant(), ZoneId.systemDefault()).format(DISPLAY_TIME);
    }

    private String csv(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        // 文本字段不可信；数值型耗时保持原格式，文本复用可逆的表格安全前缀。
        String safeText = value instanceof Number ? text
                : DataExchangeImportSupport.protectSpreadsheetValue(text);
        return '"' + safeText.replace("\"", "\"\"") + '"';
    }

    private record AuditIdentifiers(String bah, String sjh, String idCard) {
    }
}
