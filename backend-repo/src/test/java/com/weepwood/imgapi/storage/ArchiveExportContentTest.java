package com.weepwood.imgapi.storage;

import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.impl.ArchiveExportServiceImpl;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ArchiveExportContentTest {
    private static final byte[] PIXEL = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl2nWQAAAAASUVORK5CYII=");
    private final PathDO item = new PathDO("synthetic", "pixel.png", "001", "002");
    private final AtomicInteger completed = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();

    private void export(String format, InputStream input) throws IOException {
        var storage = mock(ImageStorage.class);
        when(storage.open(item)).thenReturn(input);
        var service = new ArchiveExportServiceImpl(mock(ScanService.class), storage);
        var plan = new ArchiveExportService.BatchZipExport(List.of(item));
        var progress = new ArchiveExportService.ExportProgress() {
            @Override public void onItemCompleted(int count, int total, PathDO row) {
                completed.incrementAndGet();
            }
        };
        var output = new ByteArrayOutputStream();
        if (format.equals("ZIP")) service.writeBatchZip(plan, output, progress);
        else service.writeBatchPdf(plan, output, progress);
        assertThat(output.size()).isPositive();
    }

    private InputStream pixel(long length) {
        return ImageReadStream.withLength(new ByteArrayInputStream(PIXEL) {
            @Override public void close() { closed.set(true); }
        }, length);
    }

    @ParameterizedTest
    @CsvSource({"ZIP,1,0", "PDF,1,0", "ZIP,-1,0", "PDF,-1,0",
            "ZIP,0,1", "PDF,0,1", "ZIP,0,-1", "PDF,0,-1"})
    void decodableBytesDoNotOverrideConflictingSourceOrCatalogLengths(
            String format, int responseDifference, int storedDifference) {
        item.setFileSize((long) PIXEL.length + storedDifference);
        assertThatThrownBy(() -> export(format, pixel(PIXEL.length + responseDifference)))
                .isInstanceOf(IOException.class).hasMessageContaining("长度不符");
        assertThat(completed).hasValue(0);
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"ZIP,1", "PDF,1", "ZIP,-1", "PDF,-1", "ZIP,0", "PDF,0"})
    void earlyOrLateEofWithOnlyOneKnownLengthDoesNotAdvanceProgress(String format, int difference) {
        long declared = difference == 0 ? -1L : PIXEL.length + difference;
        if (difference == 0) item.setFileSize(PIXEL.length + 1L);
        assertThatThrownBy(() -> export(format, pixel(declared)))
                .isInstanceOf(IOException.class).hasMessageContaining("长度不符");
        assertThat(completed).hasValue(0);
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"ZIP,-1,0", "PDF,-1,0", "ZIP,0,1", "PDF,0,1"})
    void acceptedSourceCompletesExactlyOnce(String format, int declared, int known) throws Exception {
        item.setFileSize(known == 0 ? 0L : (long) PIXEL.length);
        export(format, pixel(declared < 0 ? -1L : PIXEL.length));
        assertThat(completed).hasValue(1);
        assertThat(closed).isTrue();
    }

    @org.junit.jupiter.api.Test
    void validPdfSourceCanCrossMultipleReadBuffers() throws Exception {
        var pixels = new java.awt.image.BufferedImage(192, 192, java.awt.image.BufferedImage.TYPE_3BYTE_BGR);
        var bmp = new ByteArrayOutputStream();
        assertThat(javax.imageio.ImageIO.write(pixels, "bmp", bmp)).isTrue();
        assertThat(bmp.size()).isGreaterThan(65536);
        item.setFilename("large.bmp");
        item.setFileSize((long) bmp.size());
        export("PDF", ImageReadStream.withLength(new ByteArrayInputStream(bmp.toByteArray()), bmp.size()));
        assertThat(completed).hasValue(1);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ZIP", "PDF"})
    void aReadWithNoProgressDoesNotLoopOrAcknowledgeTheItem(String format) {
        var input = new InputStream() {
            int calls;
            @Override public int read() { throw new AssertionError("unexpected scalar read"); }
            @Override public int read(byte[] bytes, int start, int length) {
                if (calls++ > 0) throw new AssertionError("repeated read without progress");
                return 0;
            }
            @Override public void close() { closed.set(true); }
        };
        assertThatThrownBy(() -> export(format, input)).isInstanceOf(IOException.class)
                .hasMessageContaining("未取得数据");
        assertThat(completed).hasValue(0);
        assertThat(closed).isTrue();
    }
}
