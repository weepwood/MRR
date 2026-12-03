package com.zjcxph.imgapi.service.impl;

import com.zjcxph.imgapi.config.ImageProperties;
import com.zjcxph.imgapi.entity.PathDO;
import com.zjcxph.imgapi.entity.Scan;
import com.zjcxph.imgapi.storage.ImageStorage;
import com.zjcxph.imgapi.storage.NginxArchiveImageSource;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import com.zjcxph.imgapi.storage.ImageReadStream;
import java.io.OutputStream;
import java.util.HexFormat;
import java.util.Locale;

/**
 * OSS 迁移专用图片源：无论后端是否挂载本地目录，统一经受控 Nginx 地址读取。
 */
@Component
@Primary
public class NginxOnlyMigrationSourceResolver extends MigrationSourceResolver {

    private static final String TEMP_DIRECTORY_NAME = "mrr-oss-migration";

    private final NginxArchiveImageSource nginxSource;

    // Limit disk use per downloaded image; configurable for known large TIFF or other archives.
    @org.springframework.beans.factory.annotation.Value("${app.migration.max-source-bytes:134217728}")
    private long maxSourceBytes=134217728L;

    public NginxOnlyMigrationSourceResolver(ImageStorage imageStorage,
                                            ImageProperties imageProperties,
                                            NginxArchiveImageSource nginxSource) {
        super(imageStorage, imageProperties);
        this.nginxSource = nginxSource;
    }

    @Override
    public ResolvedSource resolve(Scan scan) throws IOException {
        validateScan(scan);
        Path directory = tempDirectory();
        Path tempFile;
        try {
            Files.createDirectories(directory);
            tempFile = Files.createTempFile(
                    directory,
                    "scan-" + scan.getId() + "-",
                    safeSuffix(scan.getFilename())
            );
        } catch (IOException | RuntimeException exception) {
            throw new SourceResolutionException("无法创建 OSS 迁移临时文件", false, exception);
        }

        try (InputStream input = nginxSource.open(toPathDO(scan))) {
            long expected=input instanceof ImageReadStream stream?stream.length():-1L;
            long limit=maxSourceBytes;
            if(limit<=0)throw new SourceValidationException("SOURCE_SIZE_LIMIT",true);
            if(expected>limit)throw new SourceValidationException("SOURCE_SIZE_LIMIT",true);
            if(expected==0)throw new SourceValidationException("SOURCE_EMPTY",false);
            var digest=org.apache.commons.codec.digest.DigestUtils.getMd5Digest();
            long size=0;
            byte[] prefix=new byte[16];int prefixSize=0;
            byte[] buffer=new byte[64*1024];
            try(OutputStream output=Files.newOutputStream(tempFile)){
                int n;
                while((n=input.read(buffer))!=-1){
                    if(n==0)continue;
                    if(n>limit-size)throw new SourceValidationException("SOURCE_SIZE_LIMIT",true);
                    if(expected>=0&&n>expected-size)throw new SourceValidationException("SOURCE_LENGTH_MISMATCH",false);
                    int keep=Math.min(n,prefix.length-prefixSize);
                    System.arraycopy(buffer,0,prefix,prefixSize,keep);prefixSize+=keep;
                    digest.update(buffer,0,n);output.write(buffer,0,n);size+=n;
                }
            }
            if(size==0)throw new SourceValidationException("SOURCE_EMPTY",false);
            if(expected>=0&&size!=expected)throw new SourceValidationException("SOURCE_LENGTH_MISMATCH",false);
            validateHeader(safeSuffix(scan.getFilename()),prefix,prefixSize);
            if (!Files.isRegularFile(tempFile) || !Files.isReadable(tempFile) || Files.size(tempFile)!=size) {
                throw new IOException("Nginx 图片读取后未生成完整可读临时文件");
            }
            return new ResolvedSource(tempFile, describe(scan), true,HexFormat.of().formatHex(digest.digest()),size);
        } catch (IOException | RuntimeException exception) {
            deleteQuietly(tempFile);
            throw new SourceResolutionException(safeMessage(exception), isPermanent(exception), exception);
        }
    }

    @Override
    public boolean canRead(Scan scan) {
        try {
            validateScan(scan);
            try (InputStream input = nginxSource.open(toPathDO(scan))) {
                long expected=input instanceof ImageReadStream stream?stream.length():-1L;
                if(maxSourceBytes<=0||expected==0||expected>maxSourceBytes)return false;
                byte[] prefix=input.readNBytes(16);
                if(prefix.length==0||prefix.length>maxSourceBytes||(expected>=0&&prefix.length>expected))return false;
                validateHeader(safeSuffix(scan.getFilename()),prefix,prefix.length);
                return true;
            }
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

    private PathDO toPathDO(Scan scan) {
        return new PathDO(
                scan.getId(),
                scan.getFolder(),
                scan.getFilename(),
                scan.getBrxh(),
                scan.getBah(),
                scan.getSjh(),
                scan.getSourceType(),
                scan.getSourceNode(),
                scan.getSourceRef(),
                scan.getOssUrl(),
                scan.getFileSize()
        );
    }

    private void validateScan(Scan scan) throws IOException {
        if (scan == null || scan.getId() == null) {
            throw new IOException("扫描记录或 Scan ID 为空");
        }
    }

    private Path tempDirectory() {
        String systemTemp = System.getProperty("java.io.tmpdir");
        if (systemTemp == null || systemTemp.isBlank()) {
            systemTemp = ".";
        }
        return Path.of(systemTemp, TEMP_DIRECTORY_NAME).toAbsolutePath().normalize();
    }

    private String safeSuffix(String filename) {
        String normalized = filename == null ? null : filename.trim();
        if (normalized == null || normalized.isEmpty()) {
            return ".bin";
        }
        int dot = normalized.lastIndexOf('.');
        if (dot < 0 || dot == normalized.length() - 1) {
            return ".bin";
        }
        String extension = normalized.substring(dot).toLowerCase(Locale.ROOT);
        return extension.matches("[.][a-z0-9]{1,10}") ? extension : ".bin";
    }

    // Signature checks catch common login/error bodies returned as 200; not a full image decode.
    private static void validateHeader(String suffix,byte[] header,int length)throws SourceValidationException{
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

    public static final class SourceValidationException extends IOException{
        private final String code;
        private final boolean permanent;
        SourceValidationException(String code,boolean permanent){super(code);this.code=code;this.permanent=permanent;}
        public String code(){return code;}
    }

    private boolean isPermanent(Throwable failure) {
        if(failure instanceof SourceValidationException validation)return validation.permanent;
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

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件还会由启动清理机制兜底。
        }
    }
}
