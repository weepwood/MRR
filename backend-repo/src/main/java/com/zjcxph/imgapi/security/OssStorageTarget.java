package com.zjcxph.imgapi.security;

import com.zjcxph.imgapi.config.OssProperties;
import java.net.URI;
import java.util.Locale;

/** Authenticated connection identity; never accepts userinfo, paths or query strings. */
public record OssStorageTarget(String endpoint, String bucket, String region) {
    public static OssStorageTarget parse(String endpoint, String bucket, String region) {
        if (endpoint == null || bucket == null || region == null || endpoint.length() > 512
                || !bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
                || bucket.contains("..") || !region.matches("[a-z0-9][a-z0-9-]{0,63}"))
            throw new IllegalArgumentException("OSS 存储目标格式无效");
        URI uri = URI.create(endpoint.contains("://") ? endpoint : "https://" + endpoint);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))
                || (uri.getPort() != -1 && uri.getPort() != 443))
            throw new IllegalArgumentException("OSS 连接地址必须为 HTTPS 服务地址");
        return new OssStorageTarget("https://" + uri.getHost().toLowerCase(Locale.ROOT), bucket, region);
    }

    public static OssStorageTarget from(OssProperties properties) {
        try { return parse(properties.getEndpoint(), properties.getBucket(), properties.getRegion()); }
        catch (IllegalArgumentException ex) { return null; }
    }

    public static boolean anyConfigured(OssProperties p) {
        return hasText(p.getEndpoint()) || hasText(p.getBucket()) || hasText(p.getRegion());
    }

    private static boolean hasText(String value) { return value != null && !value.isBlank(); }
}
