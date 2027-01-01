package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.resp.ArchiveExportJobResponse;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.service.ArchiveExportJobService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/archive-exports/jobs")
@RequirePermissions({"record:read"})
public class ArchiveExportJobListController {

    private final ArchiveExportJobService jobService;

    public ArchiveExportJobListController(ArchiveExportJobService jobService) {
        this.jobService = jobService;
    }

    @Operation(summary = "查询当前用户仍在处理的导出任务")
    @GetMapping
    public Result<List<ArchiveExportJobResponse>> listActive(
            @RequestParam String format,
            @RequestParam(defaultValue = "5") int limit,
            HttpServletRequest request) {
        var session = (AuthSession) request.getAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE);
        return Result.success(jobService.listActive(session, format, limit));
    }
}
