package com.weepwood.imgapi.security;

import com.weepwood.imgapi.config.OssProperties;
import java.net.URI;
import java.util.Locale;
import java.util.Objects;

/** Bound storage identity. Network authorization is a separate, exact server allowlist. */
public record OssStorageTarget(String endpoint, String bucket, String region, Boolean pathStyleAccess) {
    public OssStorageTarget(String endpoint,String bucket,String region) {this(endpoint,bucket,region,null);}
    public static OssStorageTarget parse(String endpoint,String bucket,String region) {return parse(endpoint,bucket,region,null);}
    public static OssStorageTarget parse(String endpoint,String bucket,String region,Boolean pathStyleAccess) {
        if (bucket == null || region == null || !bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
                || bucket.contains("..") || !region.matches("[a-z0-9][a-z0-9-]{0,63}"))
            throw new IllegalArgumentException("OSS 存储目标格式无效");
        return new OssStorageTarget(normalizeEndpoint(endpoint),bucket,region,pathStyleAccess);
    }
    public static String normalizeEndpoint(String endpoint) {
        if(endpoint==null||endpoint.isBlank()||endpoint.length()>512||!endpoint.equals(endpoint.trim()))
            throw new IllegalArgumentException("OSS 连接地址无效");
        URI uri=URI.create(endpoint.contains("://")?endpoint:"https://"+endpoint);
        String scheme=uri.getScheme().toLowerCase(Locale.ROOT);
        int port=uri.getPort();
        if(!("https".equals(scheme)||"http".equals(scheme))||uri.getHost()==null||uri.getUserInfo()!=null
            ||uri.getRawAuthority()==null||uri.getRawAuthority().endsWith(":")
            ||uri.getQuery()!=null||uri.getFragment()!=null
            ||(uri.getRawPath()!=null&&!uri.getRawPath().isEmpty()&&!"/".equals(uri.getRawPath()))
            ||port==0||port>65535||uri.getHost().contains("%"))
            throw new IllegalArgumentException("OSS 连接地址必须是 HTTP/HTTPS 服务地址，不含路径或认证信息");
        String host=uri.getHost().toLowerCase(Locale.ROOT);
        if(host.contains(":")&&!host.startsWith("["))host="["+host+"]";
        return scheme+"://"+host+((port==-1||("https".equals(scheme)&&port==443)||("http".equals(scheme)&&port==80))?"":":"+port);
    }
    /** Virtual-host style may contact bucket.endpoint, not the approved endpoint itself. */
    public String virtualHostEndpoint(){
        URI uri=URI.create(endpoint);
        String host=uri.getHost();
        if(host==null||host.contains(":")||host.matches("[0-9.]+"))
            throw new IllegalArgumentException("IP 地址请使用 Path style");
        return normalizeEndpoint(uri.getScheme()+"://"+bucket+"."+host+(uri.getPort()==-1?"":":"+uri.getPort()));
    }
    public String verificationIdentity(){
        return endpoint+"|"+bucket+"|"+region+"|"+Boolean.TRUE.equals(pathStyleAccess);
    }
    public static OssStorageTarget from(OssProperties p) {
        try{return parse(p.getEndpoint(),p.getBucket(),p.getRegion(),p.isPathStyleAccess());}
        catch(IllegalArgumentException ex){return null;}
    }
    /** Legacy encrypted targets did not bind addressing mode: preserve their server setting. */
    public boolean compatibleWith(OssStorageTarget other) {
        return other!=null&&endpoint.equals(other.endpoint)&&bucket.equals(other.bucket)&&region.equals(other.region)
            &&(pathStyleAccess==null||other.pathStyleAccess==null||Objects.equals(pathStyleAccess,other.pathStyleAccess));
    }
    public OssStorageTarget withPathStyle(boolean value){return new OssStorageTarget(endpoint,bucket,region,value);}
    public static boolean anyConfigured(OssProperties p) {
        return hasText(p.getEndpoint())||hasText(p.getBucket())||hasText(p.getRegion());
    }
    private static boolean hasText(String value){return value!=null&&!value.isBlank();}
}
