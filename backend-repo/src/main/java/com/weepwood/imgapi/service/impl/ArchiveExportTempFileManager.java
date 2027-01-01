package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.utils.ExportSizeLimitOutputStream;
import com.weepwood.imgapi.exception.BusinessException;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.InvalidPathException;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class ArchiveExportTempFileManager {

    private static final Logger logger = LoggerFactory.getLogger(ArchiveExportTempFileManager.class);
    private final AtomicLong cleanupFailures = new AtomicLong();
    private final ArchiveExportProperties properties;
    private final Map<String, Reservation> reservations = new HashMap<>();
    private final Map<Path, Integer> activeDownloads = new HashMap<>();
    private final Map<Long, Integer> userDownloads = new HashMap<>();
    private Timer verificationTime;
    private Timer firstWriteTime;
    private Timer transferTime;
    private int downloadCount;
    private Path root;

    public ArchiveExportTempFileManager(ArchiveExportProperties properties) {
        this.properties = properties;
    }

    @Autowired
    public void registerCleanupMetrics(MeterRegistry registry) {
        verificationTime = registry.timer("mrr.archive.export.download.verify");
        firstWriteTime = registry.timer("mrr.archive.export.download.first.write");
        transferTime = registry.timer("mrr.archive.export.download.transfer");
        Gauge.builder("mrr.archive.export.cleanup.failures", cleanupFailures, AtomicLong::get)
                .description("Cumulative export temporary file deletion failures")
                .register(registry);
    }

    @PostConstruct
    public void initialize() throws IOException {
        if (properties.getTempDirectory() == null || properties.getTempDirectory().isBlank()) {
            throw new IOException("导出临时目录不能为空");
        }
        if (properties.getMaxFileBytes() <= 0 || properties.getMaxTotalBytes() <= 0
                || properties.getMaxFileBytes() > properties.getMaxTotalBytes()) {
            throw new IOException("导出临时文件配额配置不正确");
        }
        if (properties.getMaxConcurrentDownloads() <= 0 || properties.getMaxConcurrentDownloadsPerUser() <= 0
                || properties.getMaxConcurrentDownloadsPerUser() > properties.getMaxConcurrentDownloads()) {
            throw new IOException("导出并发下载配额配置不正确");
        }
        Path configuredRoot = Path.of(properties.getTempDirectory()).toAbsolutePath().normalize();
        Files.createDirectories(configuredRoot);
        if (Files.isSymbolicLink(configuredRoot)) {
            throw new IOException("导出临时目录不能是符号链接");
        }
        root = configuredRoot.toRealPath();
    }

    public synchronized Reservation reserve(String jobId, long estimatedBytes, String extension) throws IOException {
        requireSafeJobId(jobId);
        String safeExtension = requireExtension(extension);
        if (reservations.containsKey(jobId)) {
            throw new BusinessException(409, "导出任务已持有临时文件预留");
        }
        if (estimatedBytes > properties.getMaxFileBytes()) {
            throw new BusinessException(413, "预计导出文件超过单文件配额");
        }

        // 运行中的任务始终按单文件最大值预留。正在写入的任务文件已经由预留额度覆盖，
        // 计算磁盘已用空间时必须排除这些文件，避免同一字节被重复计算。
        long requested = properties.getMaxFileBytes();
        long used = currentUsageBytesExcludingReservations();
        long reserved = reservations.values().stream().mapToLong(Reservation::reservedBytes).sum();
        long maxTotal = properties.getMaxTotalBytes();
        if (reserved > maxTotal
                || requested > maxTotal - reserved
                || used > maxTotal - reserved - requested) {
            throw new BusinessException(507, "导出临时文件配额不足，请清理旧任务后重试");
        }
        Path path = root.resolve(jobId + "." + safeExtension).normalize();
        if (!path.startsWith(root) || Files.isSymbolicLink(path)) {
            throw new IOException("临时文件路径越过受控目录或指向符号链接");
        }
        Reservation reservation = new Reservation(jobId, path, requested);
        reservations.put(jobId, reservation);
        return reservation;
    }

    public synchronized OutputStream openOutput(Reservation reservation) throws IOException {
        if (reservation == null || reservations.get(reservation.jobId) != reservation
                || reservation.outputOpened || !root.equals(reservation.path().getParent())
                || Files.isSymbolicLink(reservation.path()) || activeDownloads.containsKey(reservation.path())) {
            throw new IOException("临时文件预留无效或输出正在使用");
        }
        OutputStream delegate = Files.newOutputStream(
                reservation.path(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        reservation.outputOpened = true;
        return new ExportSizeLimitOutputStream(delegate, reservation.reservedBytes());
    }

    public Path requireManagedFile(String filePath) throws IOException {
        if (filePath == null || filePath.isBlank()) {
            throw new IOException("导出文件路径为空");
        }
        Path path = Path.of(filePath).toAbsolutePath().normalize();
        if (!path.startsWith(root) || Files.isSymbolicLink(path) || !Files.isRegularFile(path)) {
            throw new IOException("导出文件不存在或不在受控目录");
        }
        Path realPath = path.toRealPath();
        if (!realPath.startsWith(root)) {
            throw new IOException("导出文件越过受控目录");
        }
        return realPath;
    }

    public synchronized DownloadLease openDownload(String filePath, long userId) throws IOException {
        if (downloadCount >= properties.getMaxConcurrentDownloads()
                || userDownloads.getOrDefault(userId, 0) >= properties.getMaxConcurrentDownloadsPerUser()) {
            throw new BusinessException(429, "导出并发下载数量已达上限，请稍后重试");
        }
        Path path = requireManagedFile(filePath);
        if (!root.equals(path.getParent())) throw new IOException("导出文件不在受控目录");
        var channel = java.nio.channels.FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        try {
            long length = channel.size();
            if (length > properties.getMaxFileBytes()) {
                throw new BusinessException(413, "导出文件超过当前单文件配额，请减少选页并分批导出");
            }
            activeDownloads.merge(path, 1, Integer::sum);
            userDownloads.merge(userId, 1, Integer::sum);
            downloadCount++;
            return new DownloadLease(path, userId, channel, length);
        } catch (IOException | RuntimeException failure) {
            try { channel.close(); } catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    private synchronized void releaseDownload(Path path, long userId) {
        activeDownloads.computeIfPresent(path, (key, count) -> count == 1 ? null : count - 1);
        userDownloads.computeIfPresent(userId, (key, count) -> count == 1 ? null : count - 1);
        downloadCount--;
    }

    public final class DownloadLease implements AutoCloseable {
        private final Path path;
        private final long userId;
        private final java.nio.channels.FileChannel channel;
        private final long length;
        private final long openedAt = System.nanoTime();
        private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

        private DownloadLease(Path path, long userId, java.nio.channels.FileChannel channel, long length) {
            this.path = path;
            this.userId = userId;
            this.channel = channel;
            this.length = length;
        }

        public long length() { return length; }

        /** Verify the actual opened file, using bounded memory and positional reads. */
        public boolean matchesSha256(String expected) throws IOException {
            long started = System.nanoTime();
            try {
                return verifyDigest(expected);
            } finally {
                recordElapsed(verificationTime, started);
            }
        }

        /** Time from lease creation through the first successful server-side write. */
        public void recordFirstWrite() {
            recordElapsed(firstWriteTime, openedAt);
        }

        public void recordTransfer(long started) {
            recordElapsed(transferTime, started);
        }

        private void recordElapsed(Timer timer, long started) {
            if (timer == null) return;
            try {
                timer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            } catch (RuntimeException ignored) {
                logger.warn("Failed to record export download timing");
            }
        }

        private boolean verifyDigest(String expected) throws IOException {
            if (expected == null || !expected.matches("[0-9a-fA-F]{64}") || channel.size() != length) return false;
            var digest = org.apache.commons.codec.digest.DigestUtils.getSha256Digest();
            var buffer = java.nio.ByteBuffer.allocate(64 * 1024);
            long position = 0;
            while (position < length) {
                buffer.clear();
                buffer.limit((int) Math.min(buffer.capacity(), length - position));
                int count = channel.read(buffer, position);
                if (count <= 0) return false;
                position += count;
                buffer.flip();
                digest.update(buffer);
            }
            return channel.size() == length && java.security.MessageDigest.isEqual(
                    digest.digest(), java.util.HexFormat.of().parseHex(expected));
        }

        public void seek(long offset) throws IOException { channel.position(offset); }
        public int read(byte[] buffer, int offset, int count) throws IOException {
            return channel.read(java.nio.ByteBuffer.wrap(buffer, offset, count));
        }

        @Override public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) return;
            try { channel.close(); }
            finally { releaseDownload(path, userId); }
        }
    }

    public synchronized boolean deleteManagedFile(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return true;
        }
        try {
            Path path = Path.of(filePath).toAbsolutePath().normalize();
            if (root.equals(path.getParent())) {
                if (activeDownloads.containsKey(path)) return false;
                var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                if (attributes.isRegularFile() && (name.endsWith(".zip") || name.endsWith(".pdf"))) {
                    Files.deleteIfExists(path);
                    return true;
                }
            }
        } catch (NoSuchFileException alreadyRemoved) {
            return true;
        } catch (IOException | InvalidPathException | SecurityException exception) {
            // 保留任务路径，由后续清理重试；日志不记录内部路径和异常正文。
        }
        logger.warn("Export temporary cleanup failed; failures={}", cleanupFailures.incrementAndGet());
        return false;
    }

    public synchronized long currentUsageBytes() throws IOException {
        return calculateUsageBytes(Set.of());
    }

    private long currentUsageBytesExcludingReservations() throws IOException {
        return calculateUsageBytes(reservations.values().stream().map(Reservation::path)
                .collect(java.util.stream.Collectors.toUnmodifiableSet()));
    }

    private long calculateUsageBytes(Set<Path> excludedPaths) throws IOException {
        try (var stream = Files.list(root)) {
            long total = 0;
            var paths = stream.iterator();
            while (paths.hasNext()) {
                Path path = paths.next();
                if (excludedPaths.contains(path)) {
                    continue;
                }
                final BasicFileAttributes attributes;
                try {
                    attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException exception) {
                    // Cleanup may remove a file after the directory entry was listed.
                    continue;
                }
                if (attributes.isRegularFile()) {
                    long size = attributes.size();
                    total = size > Long.MAX_VALUE - total ? Long.MAX_VALUE : total + size;
                }
            }
            return total;
        } catch (NoSuchFileException exception) {
            return 0;
        } catch (IOException | UncheckedIOException exception) {
            // Worker logs the exception chain, so do not retain filesystem paths in a cause either.
            throw new IOException("无法核算导出临时目录占用");
        }
    }

    private synchronized void release(Reservation reservation) {
        reservations.remove(reservation.jobId, reservation);
    }

    private void requireSafeJobId(String jobId) throws IOException {
        if (jobId == null || !jobId.matches("[A-Za-z0-9-]{8,64}")) {
            throw new IOException("导出任务 ID 不合法");
        }
    }

    private String requireExtension(String extension) throws IOException {
        String normalized = extension == null ? "" : extension.trim().toLowerCase(java.util.Locale.ROOT);
        if (!normalized.equals("zip") && !normalized.equals("pdf")) {
            throw new IOException("导出文件扩展名不受支持");
        }
        return normalized;
    }

    public final class Reservation implements AutoCloseable {
        private final String jobId;
        private final Path path;
        private final long reservedBytes;
        private boolean outputOpened;

        private Reservation(String jobId, Path path, long reservedBytes) {
            this.jobId = jobId;
            this.path = path;
            this.reservedBytes = reservedBytes;
        }

        public Path path() {
            return path;
        }

        public long reservedBytes() {
            return reservedBytes;
        }

        @Override
        public void close() {
            release(this);
        }
    }
}
