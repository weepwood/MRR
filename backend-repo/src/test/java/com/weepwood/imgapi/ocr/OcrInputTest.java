package com.weepwood.imgapi.ocr;

import com.weepwood.imgapi.config.OcrRuntimeProperties;
import com.weepwood.imgapi.service.ImageContentService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

class OcrInputTest {
    @TempDir Path root;
    @Test void shortReadsDoNotSendTheBusinessCancellationCheckToTheReader() throws IOException {
        var properties = new OcrRuntimeProperties();
        properties.setTempDirectory(root.toString());
        var images = mock(ImageContentService.class);
        var bytes = new byte[1024 * 1024];
        new java.util.Random(7).nextBytes(bytes);
        var stream = new ByteArrayInputStream(bytes) {
            @Override public int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(1024, len));
            }
        };
        when(images.open(1)).thenReturn(new ImageContentService.ImageContent(stream, "synthetic.jpg",
                org.springframework.http.MediaType.IMAGE_JPEG, null));
        var input = new OcrInput(images, properties);
        var caller = Thread.currentThread();
        var localChecks = new AtomicInteger();
        var readerChecks = new AtomicInteger();
        try {
            try (var prepared = input.prepare(1, () -> {
                (Thread.currentThread() == caller ? localChecks : readerChecks).incrementAndGet();
                return false;
            })) {
                assertThat(Files.readAllBytes(prepared.path())).isEqualTo(bytes);
            }
            assertThat(readerChecks.get()).isZero();
            assertThat(localChecks.get()).isGreaterThanOrEqualTo(2);
            assertThat(root).isEmptyDirectory();
        } finally {
            input.close();
        }
    }

    @Test void checksCancellationBeforeOpeningAndAfterTheLastRead() {
        var properties = new OcrRuntimeProperties();
        properties.setTempDirectory(root.toString());
        var images = mock(ImageContentService.class);
        var closed = new AtomicBoolean();
        var stream = new ByteArrayInputStream(new byte[]{1, 2, 3}) {
            @Override public void close() throws IOException {
                super.close();
                closed.set(true);
            }
        };
        when(images.open(2)).thenReturn(new ImageContentService.ImageContent(stream, "synthetic.jpg",
                org.springframework.http.MediaType.IMAGE_JPEG, null));
        var input = new OcrInput(images, properties);
        try {
            assertThatThrownBy(() -> input.prepare(1, () -> true))
                    .isInstanceOfSatisfying(OcrFailure.class, failure -> assertThat(failure.code()).isEqualTo("CANCELLED"));
            verify(images, never()).open(1);
            var caller = Thread.currentThread();
            assertThatThrownBy(() -> input.prepare(2, () -> Thread.currentThread() == caller && closed.get()))
                    .isInstanceOfSatisfying(OcrFailure.class, failure -> assertThat(failure.code()).isEqualTo("CANCELLED"));
            assertThat(closed).isTrue();
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertThat(root).isEmptyDirectory());
        } finally {
            input.close();
        }
    }

    @Test void cancellationWhileBlockedInterruptsTheReaderAndReclaimsItsFile() {
        var properties = new OcrRuntimeProperties();
        properties.setTempDirectory(root.toString());
        var images = mock(ImageContentService.class);
        var reading = new AtomicBoolean();
        var closed = new AtomicBoolean();
        var release = new java.util.concurrent.CountDownLatch(1);
        var stream = new InputStream() {
            @Override public int read() { return -1; }
            @Override public int read(byte[] data, int offset, int length) throws IOException {
                reading.set(true);
                try {
                    release.await();
                    return -1;
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    throw new IOException("synthetic interruption");
                }
            }
            @Override public void close() { closed.set(true); }
        };
        when(images.open(1)).thenReturn(new ImageContentService.ImageContent(stream, "synthetic.jpg",
                org.springframework.http.MediaType.IMAGE_JPEG, null));
        var input = new OcrInput(images, properties);
        try {
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                    assertThatThrownBy(() -> input.prepare(1, reading::get))
                            .isInstanceOfSatisfying(OcrFailure.class, failure -> assertThat(failure.code()).isEqualTo("CANCELLED")));
            await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
                assertThat(closed).isTrue();
                assertThat(root).isEmptyDirectory();
            });
        } finally {
            release.countDown();
            input.close();
        }
    }

    @Test void blockingSourceCannotOccupyOcrWorkerPastReadDeadline() {
        var properties=new OcrRuntimeProperties();properties.setTempDirectory(root.toString());properties.setReadTimeoutMillis(100);
        var images=mock(ImageContentService.class);
        InputStream blocked=new InputStream() {
            @Override public int read() {return -1;}
            @Override public int read(byte[] b,int off,int len) throws IOException {
                try{Thread.sleep(30000);}catch(InterruptedException e){throw new IOException("synthetic interrupted read");}return -1;
            }
        };
        when(images.open(1)).thenReturn(new ImageContentService.ImageContent(blocked,"synthetic.jpg",org.springframework.http.MediaType.IMAGE_JPEG,null));
        var input=new OcrInput(images,properties);
        try {org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),()->
            assertThatThrownBy(()->input.prepare(1,()->false)).isInstanceOfSatisfying(OcrFailure.class,e->assertThat(e.code()).isEqualTo("TIMEOUT")));}
        finally {input.close();}
    }
    @Test void boundedInputAndCancellationRemoveManagedTemporaryFiles() throws IOException {
        var properties=new OcrRuntimeProperties();properties.setTempDirectory(root.toString());properties.setMaxInputBytes(100);
        var images=mock(ImageContentService.class);
        when(images.open(1)).thenAnswer(i->new ImageContentService.ImageContent(new ByteArrayInputStream(new byte[1000]),"synthetic.jpg",org.springframework.http.MediaType.IMAGE_JPEG,null));
        var input=new OcrInput(images,properties);
        try {
            assertThatThrownBy(()->input.prepare(1,()->false)).isInstanceOfSatisfying(OcrFailure.class,e->assertThat(e.code()).isEqualTo("INPUT_LIMIT"));
            assertThatThrownBy(()->input.prepare(1,()->true)).isInstanceOfSatisfying(OcrFailure.class,e->assertThat(e.code()).isEqualTo("CANCELLED"));
            // Cancellation signals a separate reader thread; it may still be closing the temporary stream.
            // Bound the eventual-cleanup check so genuine leaks still fail this test.
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
            while(System.nanoTime()<deadline) {
                try(var files=Files.list(root)) {
                    if(files.findAny().isEmpty()) break;
                }
                try {Thread.sleep(20);} catch(InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("等待 OCR 临时文件清理时被中断",interrupted);
                }
            }
            try(var files=Files.list(root)){assertThat(files.count()).isZero();}
        } finally {input.close();}
    }
}
