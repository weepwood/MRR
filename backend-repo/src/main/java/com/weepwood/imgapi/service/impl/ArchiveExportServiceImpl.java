package com.weepwood.imgapi.service.impl;

import com.itextpdf.io.image.ImageData;
import com.itextpdf.io.image.ImageDataFactory;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.geom.Rectangle;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfPage;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.kernel.pdf.canvas.PdfCanvas;
import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.dto.resp.ArchiveExportSummary;
import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.ArchiveExportCancelledException;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.storage.ImageReadStream;
import com.weepwood.imgapi.storage.ImageStorage;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import com.weepwood.imgapi.utils.ArchiveImageReadGuard;
import com.weepwood.imgapi.utils.ExportSizeLimitOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
public class ArchiveExportServiceImpl implements ArchiveExportService {

    private static final Logger logger = LoggerFactory.getLogger(ArchiveExportServiceImpl.class);
    private static final int COPY_BUFFER_SIZE = 64 * 1024;
    private static final int PDF_PAGE_MARGIN = 18;
    private static final int MAX_PDF_IMAGE_BYTES = 100 * 1024 * 1024;

    private static final Comparator<Scan> ARCHIVE_PAGE_ORDER = Comparator
            .comparing(Scan::getPages, Comparator.nullsLast(Integer::compareTo))
            .thenComparing(Scan::getId, Comparator.nullsLast(Integer::compareTo));

    private static final Comparator<Scan> BATCH_ORDER = Comparator
            .comparing(Scan::getBah, Comparator.nullsLast(String::compareTo))
            .thenComparing(Scan::getSjh, Comparator.nullsLast(String::compareTo))
            .thenComparing(ARCHIVE_PAGE_ORDER);

    private final ScanService scanService;
    private final ImageStorage imageStorage;
    private ArchiveExportProperties exportProperties = new ArchiveExportProperties();

    @Autowired
    void configureExportLimits(ArchiveExportProperties exportProperties) {
        this.exportProperties = exportProperties;
    }

    public ArchiveExportServiceImpl(ScanService scanService, ImageStorage imageStorage) {
        this.scanService = scanService;
        this.imageStorage = imageStorage;
    }

    @Override
    public void bindSource(ArchiveExportJob job) {
        if (job.getSourceRevision() != null) throw ArchiveImageReadGuard.staleExport();
        job.setSourceRevision(currentRevision(job));
    }

    @Override
    public void requireCurrentSource(ArchiveExportJob job) {
        if (job.getSourceRevision() == null || !job.getSourceRevision().equals(currentRevision(job))) {
            throw ArchiveImageReadGuard.staleExport();
        }
    }

    private String currentRevision(ArchiveExportJob job) {
        List<Integer> ids;
        if ("SELECTED_IMAGES".equals(job.getScope()) && job.getScanIds() != null) {
            try {
                ids = java.util.Arrays.stream(job.getScanIds().split(",", -1)).map(Integer::valueOf).toList();
            } catch (NumberFormatException invalid) {
                throw ArchiveImageReadGuard.staleExport();
            }
        } else if ("WHOLE_ARCHIVE".equals(job.getScope()) && job.getScanIds() == null) {
            ids = List.of();
        } else {
            throw ArchiveImageReadGuard.staleExport();
        }
        if (job.getPlannedCount() == null) throw ArchiveImageReadGuard.staleExport();
        String revision = scanService.archiveExportRevision(job.getBah(), job.getSjh(), ids, job.getPlannedCount());
        if (revision == null || revision.isBlank()) throw ArchiveImageReadGuard.staleExport();
        return revision;
    }

    @Override
    public ArchiveExportSummary summarizeArchive(String bah, String sjh) {
        ArchiveImageReadGuard.requireValidSelector(bah,sjh);
        String normalizedBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        String normalizedSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        ArchiveExportSummary summary = scanService.getLinkedArchiveExportSummaryByCode(
                normalizedBah, MedicalRecordCodeUtils.toSearchTerm(normalizedBah),
                normalizedSjh, MedicalRecordCodeUtils.toSearchTerm(normalizedSjh));
        if (summary != null) {
            ArchiveImageReadGuard.requireExportBudget(summary.itemCount(), exportProperties.getMaxWholeArchiveItems());
        }
        // Legacy/unlinked data must still pass the guarded, projected export lookup.
        return summary != null ? summary : ArchiveExportService.super.summarizeArchive(bah, sjh);
    }

    @Override
    public BatchZipExport prepareBatch(List<String> scanIds) {
        if (scanIds == null || scanIds.isEmpty()) {
            return new BatchZipExport(List.of());
        }
        List<Scan> scans = loadActiveScans(scanIds);
        scans.sort(BATCH_ORDER);
        return toExport(scans);
    }

    @Override
    public BatchZipExport prepareSelectedArchive(List<String> scanIds) {
        if (scanIds == null || scanIds.isEmpty()) {
            return new BatchZipExport(List.of());
        }
        List<Scan> scans = loadActiveScans(scanIds);
        validateSameArchive(scans);
        scans.sort(ARCHIVE_PAGE_ORDER);
        return toExport(scans);
    }

    @Override
    public BatchZipExport prepareArchive(String bah, String sjh) {
        ArchiveImageReadGuard.requireValidSelector(bah,sjh);
        String normalizedBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        String normalizedSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        List<Scan> queried = scanService.getFreshExportImagesByCode(
                normalizedBah,
                MedicalRecordCodeUtils.toSearchTerm(normalizedBah),
                normalizedSjh,
                MedicalRecordCodeUtils.toSearchTerm(normalizedSjh),
                exportProperties.getMaxWholeArchiveItems()
        );
        if (queried == null) throw new BusinessException(409,"影像查询结果异常，请重新核实");
        ArchiveImageReadGuard.requireMatchingImages(queried,normalizedBah,normalizedSjh);
        List<Scan> scans = new ArrayList<>(queried);
        scans.sort(ARCHIVE_PAGE_ORDER);
        return toExport(scans);
    }

    @Override
    public BatchZipExport prepareExternalArchive(String bah, String sjh) {
        String expected = com.weepwood.imgapi.security.ExternalArchiveGrant.keyOf(bah, sjh);
        List<Scan> fresh = scanService.getFreshExportImagesByCode(
                MedicalRecordCodeUtils.normalizeOrEmpty(bah), MedicalRecordCodeUtils.toSearchTerm(bah),
                MedicalRecordCodeUtils.normalizeOrEmpty(sjh), MedicalRecordCodeUtils.toSearchTerm(sjh),
                exportProperties.getMaxWholeArchiveItems());
        List<Scan> scans = new ArrayList<>();
        if (fresh != null) for (Scan scan : fresh) {
            if (scan != null && expected.equals(com.weepwood.imgapi.security.ExternalArchiveGrant.keyOf(scan.getBah(), scan.getSjh()))) {
                scans.add(scan);
            }
        }
        scans.sort(ARCHIVE_PAGE_ORDER);
        return toExport(scans);
    }

    @Override
    public void writeBatchZip(BatchZipExport export,
                              OutputStream outputStream,
                              ExportProgress progress) throws IOException {
        validateExportArguments(export, outputStream);
        ExportProgress effectiveProgress = progress == null ? ExportProgress.NONE : progress;

        Set<String> usedEntryNames = new HashSet<>();
        byte[] buffer = new byte[COPY_BUFFER_SIZE];
        int completed = 0;

        try (var zip = new BatchZipStream(new ExportSizeLimitOutputStream(outputStream, exportProperties.getMaxFileBytes()))) {
            for (PathDO item : export.items()) {
                ensureNotCancelled(effectiveProgress);
                String entryName = uniqueEntryName(item, usedEntryNames);
                try (InputStream input = imageStorage.open(item)) {
                    long expected = expectedImageBytes(item, input);
                    zip.putNextEntry(new ZipEntry(entryName));
                    long entryBytes = 0;
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        ensureNotCancelled(effectiveProgress);
                        if (read == 0) throw new IOException("导出影像未取得数据");
                        entryBytes += read;
                        if (expected >= 0 && entryBytes > expected) throw new IOException("导出影像长度不符");
                        zip.write(buffer, 0, read);
                    }
                    ensureNotCancelled(effectiveProgress);
                    verifyImageBytes(expected, entryBytes);
                    if (entryBytes <= 0) {
                        throw new IOException("图片内容为空");
                    }
                    zip.closeEntry();
                } catch (ArchiveExportCancelledException exception) {
                    throw exception;
                } catch (IOException exception) {
                    logger.error("ZIP 导出影像失败: scanId={}, errorType={}", item.getScanId(), exception.getClass().getSimpleName());
                    throw exportReadFailure("无法读取导出影像: " + entryName, exception);
                }
                completed++;
                effectiveProgress.onItemCompleted(completed, export.itemCount(), item);
            }
            ensureNotCancelled(effectiveProgress);
            zip.complete();
        }
    }

    // ZipOutputStream.close() calls finish() even during exception unwinding.
    // Only a fully written plan may publish the central directory.
    private static final class BatchZipStream extends ZipOutputStream {
        private BatchZipStream(OutputStream output) {
            super(output);
        }

        void complete() throws IOException {
            super.finish();
        }

        @Override
        public void finish() {
            // close() still releases the deflater and closes the underlying stream.
        }
    }

    @Override
    public void writeBatchPdf(BatchZipExport export,
                              OutputStream outputStream,
                              ExportProgress progress) throws IOException {
        validateExportArguments(export, outputStream);
        ExportProgress effectiveProgress = progress == null ? ExportProgress.NONE : progress;

        try (PdfDocument pdf = new PdfDocument(new PdfWriter(new ExportSizeLimitOutputStream(outputStream, exportProperties.getMaxFileBytes())))) {
            int written = 0;
            for (PathDO item : export.items()) {
                ensureNotCancelled(effectiveProgress);
                String imageName = sanitizeSegment(item.getFilename(), "image");
                byte[] imageBytes;
                long expected;
                try (InputStream input = imageStorage.open(item)) {
                    expected = expectedImageBytes(item, input);
                    imageBytes = readPdfImage(input, effectiveProgress, expected);
                } catch (ArchiveExportCancelledException exception) {
                    throw exception;
                } catch (IOException exception) {
                    throw exportReadFailure("无法读取 PDF 影像: " + imageName, exception);
                }
                ensureNotCancelled(effectiveProgress);
                if (imageBytes.length == 0) {
                    throw new IOException("PDF 影像内容为空: " + imageName);
                }
                if (imageBytes.length > MAX_PDF_IMAGE_BYTES) {
                    throw new IOException("单张影像超过 PDF 导出大小上限: " + imageName);
                }

                verifyImageBytes(expected, imageBytes.length);
                ImageData image;
                try {
                    image = ImageDataFactory.create(imageBytes);
                } catch (RuntimeException exception) {
                    throw new IOException("无法识别 PDF 影像: " + imageName, exception);
                }
                PageSize pageSize = image.getWidth() > image.getHeight()
                        ? PageSize.A4.rotate()
                        : PageSize.A4;
                PdfPage page = pdf.addNewPage(pageSize);
                Rectangle target = new Rectangle(
                        PDF_PAGE_MARGIN,
                        PDF_PAGE_MARGIN,
                        pageSize.getWidth() - PDF_PAGE_MARGIN * 2f,
                        pageSize.getHeight() - PDF_PAGE_MARGIN * 2f
                );
                PdfCanvas canvas = new PdfCanvas(page);
                canvas.addImageFittedIntoRectangle(image, target, false);
                canvas.release();
                page.flush();
                written++;
                effectiveProgress.onItemCompleted(written, export.itemCount(), item);
            }

            ensureNotCancelled(effectiveProgress);
            if (written == 0) {
                throw new IOException("没有可写入 PDF 的影像");
            }
        } catch (IOException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            logger.error("病案 PDF 生成失败: errorType={}", exception.getClass().getSimpleName());
            throw new IOException("病案 PDF 生成失败", exception);
        }
    }

    // 与整图核验一致。旧记录的非正长度表示未知，图源显式声明的零长度仍需核对。
    private static long expectedImageBytes(PathDO item, InputStream input) throws IOException {
        long declared = input instanceof ImageReadStream source ? source.length() : -1L;
        Long stored = item.getFileSize();
        if (stored == null || stored <= 0) return declared;
        verifyImageBytes(declared, stored);
        return stored;
    }

    private static void verifyImageBytes(long expected, long actual) throws IOException {
        if (expected >= 0 && expected != actual) throw new IOException("导出影像长度不符");
    }

    private byte[] readPdfImage(InputStream input, ExportProgress progress, long expected) throws IOException {
        // Retain the existing per-image size limit while observing cancellation between reads.
        // readNBytes already implements bounded chunk allocation; wrap its underlying reads.
        InputStream cancellable = new java.io.FilterInputStream(input) {
            @Override public int read(byte[] buffer, int offset, int count) throws IOException {
                ensureNotCancelled(progress);
                int read = super.read(buffer, offset, Math.min(count, COPY_BUFFER_SIZE));
                ensureNotCancelled(progress);
                if (read == 0 && count > 0) throw new IOException("导出影像未取得数据");
                return read;
            }
            @Override public int read() throws IOException {
                ensureNotCancelled(progress);
                int read = super.read();
                ensureNotCancelled(progress);
                return read;
            }
        };
        int limit = expected < 0 ? MAX_PDF_IMAGE_BYTES : (int) Math.min(expected, MAX_PDF_IMAGE_BYTES);
        return cancellable.readNBytes(limit + 1);
    }

    private IOException exportReadFailure(String prefix, IOException exception) {
        String reason = exception.getMessage();
        if (reason == null || reason.isBlank() || prefix.equals(reason)) {
            return new IOException(prefix, exception);
        }
        return new IOException(prefix + "；原因：" + reason, exception);
    }

    private void ensureNotCancelled(ExportProgress progress) throws ArchiveExportCancelledException {
        if (progress.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new ArchiveExportCancelledException();
        }
    }

    private List<Scan> loadActiveScans(List<String> rawIds) {
        LinkedHashSet<Integer> uniqueIds = new LinkedHashSet<>();
        for (String rawId : rawIds) {
            String value = rawId == null ? "" : rawId.trim();
            if (value.isEmpty()) {
                throw new BusinessException(400, "影像 ID 不能为空");
            }
            final int id;
            try {
                id = Integer.parseInt(value);
            } catch (NumberFormatException exception) {
                throw new BusinessException(400, "影像 ID 格式不正确");
            }
            if (id <= 0) {
                throw new BusinessException(400, "影像 ID 必须大于 0");
            }
            if (!uniqueIds.add(id)) {
                throw new BusinessException(400, "导出请求包含重复影像 ID");
            }
        }

        List<Integer> ids = List.copyOf(uniqueIds);
        List<Scan> queried = scanService.findActiveByIds(ids);
        if (queried == null || queried.size() != ids.size()) {
            throw missingSelection();
        }
        Set<Integer> returnedIds = new HashSet<>();
        for (Scan scan : queried) {
            if (scan == null || scan.getId() == null || !uniqueIds.contains(scan.getId())
                    || !returnedIds.add(scan.getId())) {
                throw missingSelection();
            }
        }
        return new ArrayList<>(queried);
    }

    private BusinessException missingSelection() {
        return new BusinessException(404, "部分影像不存在或已失效，请刷新病案后重试");
    }

    private void validateSameArchive(List<Scan> scans) {
        if (scans.isEmpty()) {
            throw new BusinessException(404, "未找到可导出的影像");
        }
        Scan first = scans.getFirst();
        var expected = EncounterReadIdentity.read(first.getBah(), first.getSjh());
        if (expected == null) {
            throw new BusinessException(400, "影像缺少可验证的病案标识");
        }
        Long expectedArchiveId = first.getArchiveId();
        for (Scan scan : scans) {
            var observed = EncounterReadIdentity.read(scan.getBah(), scan.getSjh());
            if (!EncounterReadIdentity.same(expected, observed)) {
                throw new BusinessException(400, "选中的影像必须属于同一份病案");
            }
            // Preserve the older exact-selector compatibility boundary for selected
            // exports. Normalized identity equivalence alone cannot merge old aliases.
            if (!(expected.high() ? expected.sjh().equals(observed.sjh())
                    : expected.bah().equals(observed.bah()))
                    || !Objects.equals(expectedArchiveId, scan.getArchiveId())
                    || (scan.getArchiveId() != null && !EncounterReadIdentity.validArchiveId(scan.getArchiveId()))) {
                throw new BusinessException(400, "选中的影像必须属于同一份病案");
            }
        }
    }

    private BatchZipExport toExport(List<Scan> scans) {
        List<PathDO> items = scans.stream()
                .filter(Objects::nonNull)
                .map(PathDO::fromScan)
                .toList();
        return new BatchZipExport(items);
    }

    private void validateExportArguments(BatchZipExport export, OutputStream outputStream) {
        if (export == null) {
            throw new IllegalArgumentException("导出计划不能为空");
        }
        if (outputStream == null) {
            throw new IllegalArgumentException("输出流不能为空");
        }
    }

    private String uniqueEntryName(PathDO item, Set<String> usedEntryNames) {
        String archiveCode = sanitizeSegment(item.getBah(), "unknown");
        String filename = sanitizeSegment(item.getFilename(), "image");
        String candidate = archiveCode + "/" + filename;
        if (usedEntryNames.add(candidate)) {
            return candidate;
        }

        int extensionIndex = filename.lastIndexOf('.');
        String stem = extensionIndex <= 0 ? filename : filename.substring(0, extensionIndex);
        String extension = extensionIndex <= 0 ? "" : filename.substring(extensionIndex);
        int suffix = 2;
        do {
            candidate = archiveCode + "/" + stem + "-" + suffix + extension;
            suffix++;
        } while (!usedEntryNames.add(candidate));
        return candidate;
    }

    private String sanitizeSegment(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String sanitized = value.trim()
                .replaceAll("[\\\\/:*?\"<>|]", "_")
                .replace("..", "_");
        return sanitized.isBlank() ? fallback : sanitized;
    }
}
