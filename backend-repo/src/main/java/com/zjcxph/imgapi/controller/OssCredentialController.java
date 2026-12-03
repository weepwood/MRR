package com.zjcxph.imgapi.controller;

import com.zjcxph.imgapi.annotation.RequirePermissions;
import com.zjcxph.imgapi.common.Result;
import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.security.OssCredentialVault;
import com.zjcxph.imgapi.security.OssCredentialsProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/system/oss-credentials")
@RequirePermissions("system:manage")
public class OssCredentialController {
    private final OssCredentialVault vault;
    private final OssCredentialsProvider provider;

    public OssCredentialController(OssCredentialVault vault, OssCredentialsProvider provider) {
        this.vault = vault;
        this.provider = provider;
    }

    @GetMapping
    public Result<Map<String, Object>> status(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        long saved = vault.latestGeneration();
        return Result.success(Map.of("enabled", vault.isEnabled(), "saved", saved > 0,
                "pendingRestart", saved > 0 && saved != provider.loadedGeneration()));
    }

    @PostMapping
    @RequirePermissions("system:manage")
    public Result<Void> update(@RequestBody WriteRequest body, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if (!safeTransport(request)) throw new BusinessException(403, "请通过 HTTPS 或本机地址配置 OSS 凭据");
        if (body == null) throw new BusinessException(400, "配置内容不能为空");
        vault.save(body.getAccessKeyId(), body.getAccessKeySecret(), body.getCurrentPassword());
        return Result.<Void>success(null).message("凭据已保存，重启后生效");
    }

    static boolean safeTransport(HttpServletRequest request) {
        if (request.isSecure()) return true;
        String remote = request.getRemoteAddr();
        boolean loopback = "127.0.0.1".equals(remote) || "::1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote);
        if (!loopback) return false;
        String proto = request.getHeader("X-Forwarded-Proto");
        if (proto != null) return "https".equalsIgnoreCase(proto.trim());
        if (request.getHeader("Forwarded") != null || request.getHeader("X-Forwarded-For") != null) return false;
        String host = request.getServerName();
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host)
                || "0:0:0:0:0:0:0:1".equals(host);
    }

    public static final class WriteRequest {
        private String accessKeyId;
        private String accessKeySecret;
        private String currentPassword;
        public String getAccessKeyId() { return accessKeyId; }
        public void setAccessKeyId(String value) { accessKeyId = value; }
        public String getAccessKeySecret() { return accessKeySecret; }
        public void setAccessKeySecret(String value) { accessKeySecret = value; }
        public String getCurrentPassword() { return currentPassword; }
        public void setCurrentPassword(String value) { currentPassword = value; }
        @Override public String toString() { return "WriteRequest[REDACTED]"; }
    }
}
