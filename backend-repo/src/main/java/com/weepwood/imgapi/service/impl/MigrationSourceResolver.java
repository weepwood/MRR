package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.storage.ImageStorage;
import com.weepwood.imgapi.storage.ImageReadStream;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.util.HexFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 为 OSS 迁移解析可读取的源文件。
 *
 * <p>本地文件可直接上传；NAS、HTTP、Nginx 等来源通过现有 ImageStorage
 * 读取并物化为单个临时文件，上传结束后立即删除。</p>
 */
@Component
public class MigrationSourceResolver {

    private static final Logger logger = LoggerFactory.getLogger(MigrationSourceResolver.class);
    private static final Set<String> DIRECT_LOCAL_TYPES = Set.of("", "AUTO", "LOCAL", "OSS");
    private static final Duration STALE_TEMP_AGE = Duration.ofHours(24);
    private static final int MAX_STARTUP_CLEANUP_FILES = 10_000;

    @org.springframework.beans.factory.annotation.Value("${app.migration.max-source-bytes:134217728}")
    private long maxSourceBytes = 134217728L;

    private final ImageStorage imageStorage;
    private final ImageProperties imageProperties;

    public MigrationSourceResolver(ImageStorage imageStorage, ImageProperties imageProperties) {
        this.imageStorage = imageStorage;
        this.imageProperties = imageProperties;
    }

    @PostConstruct
    public void cleanupStaleTemporaryFiles() {
        Path directory = MigrationTempFiles.directory();
        if(!Files.exists(directory,java.nio.file.LinkOption.NOFOLLOW_LINKS))return;
        try{MigrationTempFiles.validate(directory);}
        catch(IOException|RuntimeException unsafe){
            logger.warn("Migration temporary directory is unsafe; cleanup skipped");
            return;
        }
        Instant cutoff = Instant.now().minus(STALE_TEMP_AGE);
        int deleted = 0;
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.limit(MAX_STARTUP_CLEANUP_FILES).toList()) {
                try {
                    if (file.getFileName().toString().matches("scan-[0-9]+-[0-9]+[.][a-z0-9]{1,10}")
                            && Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            && Files.getLastModifiedTime(file,java.nio.file.LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff)
                            && Files.deleteIfExists(file)) {
                        deleted++;
                    }
                } catch (IOException exception) {
                    logger.debug("Unable to delete stale migration temporary file: type={}",exception.getClass().getSimpleName());
                }
            }
        } catch (IOException exception) {
            logger.warn("Unable to inspect migration temporary directory: type={}",exception.getClass().getSimpleName());
        }
        if (deleted > 0) {
            logger.info("Deleted {} stale OSS migration temporary files", deleted);
        }
    }

    public ResolvedSource resolve(Scan scan) throws IOException {
        try {
            validateScan(scan);
            Path directPath = resolveDirectPath(scan);
            if (directPath != null && Files.isRegularFile(directPath) && Files.isReadable(directPath)) {
                return new ResolvedSource(directPath, directPath.toString(), false);
            }
        } catch (IOException | InvalidPathException exception) {
            throw new SourceResolutionException(safeMessage(exception), true, exception);
        }

        return resolveStream(scan);
    }

    InputStream openSource(Scan scan) throws IOException {
        return imageStorage.open(PathDO.fromScan(scan));
    }

    // 兼容路径允许旧格式。强制 Nginx 路径继续检查已知文件头。
    void validateHeader(String suffix, byte[] header, int length) throws SourceValidationException { }

    boolean isPermanent(Throwable failure) {
        return classifyFailure(failure) == FailureNature.PERMANENT;
    }

    final ResolvedSource resolveStream(Scan scan) throws IOException {
        Path directory = MigrationTempFiles.directory();
        Path tempFile;
        try {
            tempFile = MigrationTempFiles.create(
                    directory,
                    "scan-" + scan.getId() + "-",
                    safeSuffix(scan.getFilename())
            );
        } catch (IOException | RuntimeException exception) {
            throw new SourceResolutionException("无法创建 OSS 迁移临时文件", false, exception);
        }

        try {
            checkInterrupted();
            ResolvedSource source;
            try (InputStream input = openSource(scan)) {
                source = writeSource(scan, input, tempFile);
            }
            // 读到 EOF 或关闭响应时收到中断，不能把前缀交给上传流程。
            checkInterrupted();
            if (!Files.isRegularFile(tempFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("迁移临时文件不可用");
            }
            // 响应已关闭。验证实际可读和最终文件长度后，才交给上传流程。
            try (var completed = Files.newByteChannel(tempFile, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                if (completed.size() != source.sourceSize()) {
                    throw new SourceValidationException("SOURCE_LENGTH_MISMATCH", false);
                }
            }
            checkInterrupted();
            return source;
        } catch (IOException | RuntimeException failure) {
            deleteQuietly(tempFile);
            boolean permanent = failure instanceof SourceValidationException validation
                    ? validation.permanent : isPermanent(failure);
            throw new SourceResolutionException(safeMessage(failure), permanent, failure);
        }
    }

    private static void checkInterrupted() throws java.io.InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.io.InterruptedIOException("迁移读源已中断");
        }
    }

    private long expectedLength(InputStream input) throws SourceValidationException {
        long expected = input instanceof ImageReadStream stream ? stream.length() : -1L;
        if (maxSourceBytes <= 0 || expected > maxSourceBytes) {
            throw new SourceValidationException("SOURCE_SIZE_LIMIT", true);
        }
        if (expected == 0) throw new SourceValidationException("SOURCE_EMPTY", false);
        return expected;
    }

    private ResolvedSource writeSource(Scan scan, InputStream input, Path tempFile) throws IOException {
        long expected = expectedLength(input);
        var digest = org.apache.commons.codec.digest.DigestUtils.getMd5Digest();
        long size = 0;
        byte[] prefix = new byte[16];
        int prefixSize = 0;
        byte[] buffer = new byte[64 * 1024];
        // 写入已经创建的私有文件，保留原有权限和文件身份。
        try (var output = Files.newOutputStream(tempFile, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            while (true) {
                int n = readChunk(input, buffer, 0);
                if (n < 0) break;
                if (n > maxSourceBytes - size) throw new SourceValidationException("SOURCE_SIZE_LIMIT", true);
                if (expected >= 0 && n > expected - size) {
                    throw new SourceValidationException("SOURCE_LENGTH_MISMATCH", false);
                }
                int keep = Math.min(n, prefix.length - prefixSize);
                System.arraycopy(buffer, 0, prefix, prefixSize, keep);
                prefixSize += keep;
                digest.update(buffer, 0, n);
                output.write(buffer, 0, n);
                size += n;
            }
        }
        if (size == 0) throw new SourceValidationException("SOURCE_EMPTY", false);
        if (expected >= 0 && size != expected) throw new SourceValidationException("SOURCE_LENGTH_MISMATCH", false);
        validateHeader(safeSuffix(scan.getFilename()), prefix, prefixSize);
        return new ResolvedSource(tempFile, describe(scan), true, HexFormat.of().formatHex(digest.digest()), size);
    }

    // 预检和实际写入都不重试无进展的读取，并在每个分块前响应中断。
    private static int readChunk(InputStream input, byte[] buffer, int offset) throws IOException {
        checkInterrupted();
        int n = input.read(buffer, offset, buffer.length - offset);
        if (n == 0) throw new IOException("迁移读源未取得数据");
        return n;
    }

    final boolean canReadStream(Scan scan) throws IOException {
        checkInterrupted();
        try (InputStream input = openSource(scan)) {
            long expected = expectedLength(input);
            byte[] prefix = new byte[16];
            int size = 0;
            while (size < prefix.length) {
                int n = readChunk(input, prefix, size);
                if (n < 0) break;
                size += n;
            }
            if (size == 0 || size > maxSourceBytes || (expected >= 0 && size != Math.min(prefix.length, expected))) {
                throw new SourceValidationException("SOURCE_LENGTH_MISMATCH", false);
            }
            validateHeader(safeSuffix(scan.getFilename()), prefix, size);
        }
        checkInterrupted();
        return true;
    }

    public boolean canRead(Scan scan) {
        try {
            validateScan(scan);
            Path directPath = resolveDirectPath(scan);
            if (directPath != null && Files.isRegularFile(directPath) && Files.isReadable(directPath)) {
                return true;
            }
            return canReadStream(scan);
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    public boolean isLocalBasePathConfigured() {
        return trimToNull(imageProperties.getBasePath()) != null;
    }

    public boolean isLocalBasePathReadable() {
        String basePath = trimToNull(imageProperties.getBasePath());
        if (basePath == null) {
            return false;
        }
        Path path = Path.of(basePath).toAbsolutePath().normalize();
        return Files.isDirectory(path) && Files.isReadable(path);
    }

    public String describe(Scan scan) {
        String sourceType = normalizeType(scan == null ? null : scan.getSourceType());
        if (sourceType.isEmpty()) {
            sourceType = "AUTO";
        }
        return sourceType + ":scan:" + (scan == null || scan.getId() == null ? "unknown" : scan.getId());
    }

    private Path resolveDirectPath(Scan scan) throws IOException {
        String sourceType = normalizeType(scan.getSourceType());
        if (!DIRECT_LOCAL_TYPES.contains(sourceType)) {
            return null;
        }
        String basePath = trimToNull(imageProperties.getBasePath());
        if (basePath == null) {
            return null;
        }
        Path base = Path.of(basePath).toAbsolutePath().normalize();
        Path relative = legacyRelativePath(scan);
        Path resolved = base.resolve(relative).normalize();
        if (!resolved.startsWith(base)) {
            throw new IOException("图片源路径越出已配置根目录");
        }
        return resolved;
    }

    private Path legacyRelativePath(Scan scan) throws IOException {
        String sourceType = normalizeType(scan.getSourceType());
        String sourceRef = trimToNull(scan.getSourceRef());
        if ("LOCAL".equals(sourceType) && sourceRef != null) {
            return controlledRelativePath(sourceRef);
        }

        String folder = safeSegment(scan.getFolder(), "folder");
        if (folder.length() < 5) {
            throw new IOException("folder 长度不足 5 位");
        }
        String bah = safeSegment(scan.getBah(), "bah");
        String directoryKey = MedicalRecordCodeUtils.requiresSjhForBah(bah)
                ? safeSegment(scan.getSjh(), "sjh")
                : safeSegment(scan.getBrxh(), "brxh");
        String filename = safeSegment(scan.getFilename(), "filename");
        return Path.of(folder.substring(0, 5), folder, directoryKey + "-" + bah, filename);
    }

    private Path controlledRelativePath(String sourceRef) throws IOException {
        String normalized = sourceRef.trim().replace('\\', '/');
        if (normalized.indexOf('\0') >= 0
                || normalized.contains(":")
                || normalized.startsWith("/")
                || normalized.startsWith("//")) {
            throw new IOException("图片来源引用必须是受控相对路径");
        }
        Path relative = Path.of(normalized).normalize();
        if (relative.isAbsolute() || relative.startsWith("..")) {
            throw new IOException("图片来源引用必须是受控相对路径");
        }
        return relative;
    }

    final void validateScan(Scan scan) throws IOException {
        if (scan == null || scan.getId() == null) {
            throw new IOException("扫描记录或 Scan ID 为空");
        }
    }

    private String safeSegment(String value, String field) throws IOException {
        String normalized = trimToNull(value);
        if (normalized == null) {
            throw new IOException(field + " 不能为空");
        }
        if (normalized.equals(".")
                || normalized.equals("..")
                || normalized.contains("/")
                || normalized.contains("\\")
                || normalized.indexOf('\0') >= 0
                || normalized.contains(":")) {
            throw new IOException(field + " 包含非法路径字符");
        }
        return normalized;
    }

    final String safeSuffix(String filename) {
        String normalized = trimToNull(filename);
        if (normalized == null) {
            return ".bin";
        }
        int dot = normalized.lastIndexOf('.');
        if (dot < 0 || dot == normalized.length() - 1) {
            return ".bin";
        }
        String extension = normalized.substring(dot).toLowerCase(Locale.ROOT);
        return extension.matches("\\.[a-z0-9]{1,10}") ? extension : ".bin";
    }

    private FailureNature classifyFailure(Throwable failure) {
        if (failure == null) {
            return FailureNature.UNKNOWN;
        }

        Throwable[] suppressed = failure.getSuppressed();
        if (suppressed.length > 0) {
            boolean allPermanent = true;
            for (Throwable item : suppressed) {
                FailureNature itemNature = classifyFailure(item);
                if (itemNature == FailureNature.TRANSIENT) {
                    return FailureNature.TRANSIENT;
                }
                if (itemNature != FailureNature.PERMANENT) {
                    allPermanent = false;
                }
            }
            return allPermanent ? FailureNature.PERMANENT : FailureNature.UNKNOWN;
        }

        if (failure instanceof SocketTimeoutException
                || failure instanceof ConnectException
                || failure instanceof SocketException) {
            return FailureNature.TRANSIENT;
        }
        if (failure instanceof NoSuchFileException
                || failure instanceof FileNotFoundException
                || failure instanceof InvalidPathException
                || failure instanceof IllegalArgumentException) {
            return FailureNature.PERMANENT;
        }

        Throwable cause = failure.getCause();
        if (cause != null && cause != failure) {
            FailureNature causeNature = classifyFailure(cause);
            if (causeNature != FailureNature.UNKNOWN) {
                return causeNature;
            }
        }

        String message = safeMessage(failure).toLowerCase(Locale.ROOT);
        if (message.contains("timeout")
                || message.contains("timed out")
                || message.contains("超时")
                || message.contains("connection reset")
                || message.contains("connection refused")
                || message.contains("连接中断")
                || message.contains("连接失败")) {
            return FailureNature.TRANSIENT;
        }
        if (message.contains("status 404")
                || message.contains("状态码 404")
                || message.contains("not found")
                || message.contains("不存在")
                || message.contains("不可读")
                || message.contains("不能为空")
                || message.contains("非法")
                || message.contains("越出")
                || message.contains("没有可用")
                || message.contains("access denied")
                || message.contains("forbidden")
                || message.contains("无权限")) {
            return FailureNature.PERMANENT;
        }
        return FailureNature.UNKNOWN;
    }

    private String safeMessage(Throwable error) {
        if (error == null || error.getMessage() == null || error.getMessage().isBlank()) {
            return error == null ? "未知图片源错误" : error.getClass().getSimpleName();
        }
        String message = error.getMessage().replace('\r', ' ').replace('\n', ' ').trim();
        return message.length() <= 1000 ? message : message.substring(0, 1000);
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            logger.warn("Unable to delete migration temporary file: type={}",exception.getClass().getSimpleName());
        }
    }

    private String normalizeType(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private enum FailureNature {
        PERMANENT,
        TRANSIENT,
        UNKNOWN
    }

    public static final class SourceValidationException extends IOException {
        private final String code;
        private final boolean permanent;

        SourceValidationException(String code, boolean permanent) {
            super(code);
            this.code = code;
            this.permanent = permanent;
        }

        public String code() { return code; }
    }

    public static final class SourceResolutionException extends IOException {
        private final boolean permanent;

        public SourceResolutionException(String message, boolean permanent, Throwable cause) {
            super(message, cause);
            this.permanent = permanent;
        }

        public boolean isPermanent() {
            return permanent;
        }
    }

    public record ResolvedSource(Path path, String description, boolean temporary, String sourceMd5, Long sourceSize) implements AutoCloseable {
        public ResolvedSource(Path path, String description, boolean temporary) {
            this(path, description, temporary, null, null);
        }
        @Override
        public void close() {
            if (temporary) {
                deleteQuietly(path);
            }
        }
    }
}
