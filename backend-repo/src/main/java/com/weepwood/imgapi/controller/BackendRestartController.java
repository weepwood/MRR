package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.BackendRestartGate;
import com.weepwood.imgapi.service.BackendRestartService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(BackendRestartGate.PATH)
@RequirePermissions("system:manage")
public class BackendRestartController {
    private final BackendRestartService service;
    public BackendRestartController(BackendRestartService service) { this.service = service; }

    @GetMapping
    public Result<Map<String, Object>> status(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return Result.success(service.status());
    }

    @PostMapping
    @RequirePermissions("system:manage")
    public Result<Map<String, Object>> restart(@RequestBody RestartRequest body, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if (!OssCredentialController.safeTransport(request))
            throw new BusinessException(403, "请通过 HTTPS 或本机地址申请重启");
        if (body == null || !Boolean.TRUE.equals(body.confirmed()))
            throw new BusinessException(400, "请明确确认重启");
        return Result.success(service.request(body.currentPassword()));
    }
    public record RestartRequest(String currentPassword, Boolean confirmed) {
        @Override public String toString() { return "RestartRequest[REDACTED]"; }
    }
}
