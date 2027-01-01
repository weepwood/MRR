package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.storage.ImageStorage;
import com.weepwood.imgapi.storage.NginxArchiveImageSource;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.util.Locale;

/**
 * OSS 迁移专用图片源：无论后端是否挂载本地目录，统一经受控 Nginx 地址读取。
 */
@Component
@Primary
public class NginxOnlyMigrationSourceResolver extends MigrationSourceResolver {

    private final NginxArchiveImageSource nginxSource;

    public NginxOnlyMigrationSourceResolver(ImageStorage imageStorage,
                                            ImageProperties imageProperties,
                                            NginxArchiveImageSource nginxSource) {
        super(imageStorage, imageProperties);
        this.nginxSource = nginxSource;
    }

    @Override
    public ResolvedSource resolve(Scan scan) throws IOException {
        validateScan(scan);
        return resolveStream(scan);
    }

    @Override
    InputStream openSource(Scan scan) throws IOException {
        return nginxSource.open(PathDO.fromScan(scan));
    }

    @Override
    public boolean canRead(Scan scan) {
        try {
            validateScan(scan);
            return canReadStream(scan);
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    @Override
    public boolean isLocalBasePathConfigured() {
        // 迁移任务不再依赖后端本地目录，Nginx 可用性由抽样读取验证。
        return true;
    }

    @Override
    public boolean isLocalBasePathReadable() {
        return false;
    }

    @Override
    public String describe(Scan scan) {
        return "NGINX:scan:" + (scan == null || scan.getId() == null ? "unknown" : scan.getId());
    }

    // Signature checks catch common login/error bodies returned as 200; not a full image decode.
    @Override
    void validateHeader(String suffix,byte[] header,int length)throws SourceValidationException{
        boolean valid=switch(suffix){
            case ".jpg",".jpeg" -> starts(header,length,0xff,0xd8,0xff);
            case ".png" -> starts(header,length,0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a);
            case ".gif" -> starts(header,length,0x47,0x49,0x46,0x38,0x37,0x61)||starts(header,length,0x47,0x49,0x46,0x38,0x39,0x61);
            case ".bmp" -> starts(header,length,0x42,0x4d);
            case ".tif",".tiff" -> starts(header,length,0x49,0x49,0x2a,0)||starts(header,length,0x4d,0x4d,0,0x2a)
                    ||starts(header,length,0x49,0x49,0x2b,0)||starts(header,length,0x4d,0x4d,0,0x2b);
            case ".webp" -> length>=12&&starts(header,length,0x52,0x49,0x46,0x46)
                    &&header[8]=='W'&&header[9]=='E'&&header[10]=='B'&&header[11]=='P';
            default -> true; // Preserve opaque legacy formats. No claim of format validation for them.
        };
        if(!valid)throw new SourceValidationException("SOURCE_FORMAT_MISMATCH",true);
    }

    private static boolean starts(byte[] data,int length,int... signature){
        if(length<signature.length)return false;
        for(int i=0;i<signature.length;i++)if((data[i]&255)!=signature[i])return false;
        return true;
    }

    @Override
    boolean isPermanent(Throwable failure) {
        if (failure instanceof SocketTimeoutException
                || failure instanceof ConnectException
                || failure instanceof SocketException) {
            return false;
        }
        if (failure instanceof FileNotFoundException
                || failure instanceof NoSuchFileException
                || failure instanceof InvalidPathException
                || failure instanceof IllegalArgumentException) {
            return true;
        }
        Throwable cause = failure.getCause();
        if (cause != null && cause != failure) {
            if (isPermanent(cause)) {
                return true;
            }
            if (cause instanceof SocketTimeoutException
                    || cause instanceof ConnectException
                    || cause instanceof SocketException) {
                return false;
            }
        }
        String message = safeMessage(failure).toLowerCase(Locale.ROOT);
        return message.contains("状态码 404")
                || message.contains("status 404")
                || message.contains("not found")
                || message.contains("不存在")
                || message.contains("非法")
                || message.contains("不能为空");
    }

    private String safeMessage(Throwable error) {
        if (error == null || error.getMessage() == null || error.getMessage().isBlank()) {
            return error == null ? "未知 Nginx 图片源错误" : error.getClass().getSimpleName();
        }
        String message = error.getMessage()
                .replace((char) 13, ' ')
                .replace((char) 10, ' ')
                .trim();
        return message.length() <= 1000 ? message : message.substring(0, 1000);
    }
}
