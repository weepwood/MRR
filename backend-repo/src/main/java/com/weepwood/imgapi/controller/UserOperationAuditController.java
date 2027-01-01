package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.resp.UserOperationReport;
import com.weepwood.imgapi.service.UserOperationAuditService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/api/v1/logs/audit")
@RequirePermissions({"log:read"})
public class UserOperationAuditController {
    private final UserOperationAuditService service;

    public UserOperationAuditController(UserOperationAuditService service) { this.service = service; }

    @Operation(summary = "最近十分钟用户操作预警组数，不返回账号及明细")
    @GetMapping("/operations/watch")
    public Result<UserOperationReport.Watch> watch(HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store, max-age=0");
        return Result.success(service.watch());
    }

    @Operation(summary = "查询用户操作、响应分布与账号汇总（默认近 24 小时，最多 7 天）")
    @GetMapping("/operations")
    public Result<UserOperationReport> operations(
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeTime,
            @RequestParam(required = false) Long beforeId,
            @RequestParam(defaultValue = "false") boolean changesOnly,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store, max-age=0");
        return Result.success(service.query(startTime, endTime, username, action, outcome, beforeTime, beforeId, changesOnly));
    }
}
