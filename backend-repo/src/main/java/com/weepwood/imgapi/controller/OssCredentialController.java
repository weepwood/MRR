package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.OssCredentialVault;
import com.weepwood.imgapi.security.OssCredentialsProvider;
import com.weepwood.imgapi.security.OssStorageTarget;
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
        var stored = vault.loadForStartup();
        long saved = stored == null ? 0 : stored.generation();
        long loaded = provider.loadedGeneration();
        if (saved < loaded || (stored != null && saved <= 0)) {
            throw new BusinessException(409, "OSS 配置版本不一致，请核对服务与存储状态");
        }
        var result = new java.util.LinkedHashMap<String, Object>();
        var properties = provider.effectiveProperties();
        var target = OssStorageTarget.from(properties);
        if (stored != null) {
            var pending = vault.decryptForStartup(stored).target();
            if (pending != null) {
                target = pending.pathStyleAccess() == null ? pending.withPathStyle(properties.isPathStyleAccess()) : pending;
            }
        }
        result.put("enabled", vault.isEnabled());
        result.put("saved", saved > 0);
        result.put("pendingRestart", saved > loaded);
        result.put("target", target == null ? Map.of("endpoint", java.util.Objects.toString(properties.getEndpoint(), ""),
                "bucket", java.util.Objects.toString(properties.getBucket(), ""), "region", java.util.Objects.toString(properties.getRegion(), ""), "pathStyleAccess", properties.isPathStyleAccess()) : target);
        result.put("targetLocked", target != null || OssStorageTarget.anyConfigured(properties));
        return Result.success(result);
    }

    @PostMapping
    @RequirePermissions("system:manage")
    public Result<Void> update(@RequestBody WriteRequest body, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if (!safeTransport(request)) throw new BusinessException(403, "请通过 HTTPS 或本机地址配置 OSS 凭据");
        if (body == null) throw new BusinessException(400, "配置内容不能为空");
        if (body.getEndpoint() == null && body.getBucket() == null && body.getRegion() == null && body.getPathStyleAccess()==null) {
            vault.save(body.getAccessKeyId(), body.getAccessKeySecret(), body.getCurrentPassword());
        } else {
            OssStorageTarget target;
            try { target = OssStorageTarget.parse(body.getEndpoint(), body.getBucket(), body.getRegion(), body.getPathStyleAccess()); }
            catch (IllegalArgumentException ex) { throw new BusinessException(400, "OSS 存储目标格式无效，请填写允许列表中的 HTTP/HTTPS 地址、Bucket 和区域"); }
            vault.save(body.getAccessKeyId(), body.getAccessKeySecret(), body.getCurrentPassword(), target, provider.effectiveProperties());
        }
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
        private Boolean pathStyleAccess;
        public Boolean getPathStyleAccess(){return pathStyleAccess;}
        public void setPathStyleAccess(Boolean value){pathStyleAccess=value;}
        private String endpoint;
        private String bucket;
        private String region;
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String value) { endpoint = value; }
        public String getBucket() { return bucket; }
        public void setBucket(String value) { bucket = value; }
        public String getRegion() { return region; }
        public void setRegion(String value) { region = value; }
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
