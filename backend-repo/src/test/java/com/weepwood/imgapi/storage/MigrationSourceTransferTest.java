package com.weepwood.imgapi.storage;

import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.impl.MigrationSourceResolver;
import com.weepwood.imgapi.service.impl.NginxOnlyMigrationSourceResolver;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MigrationSourceTransferTest {
    private final Scan scan = new Scan();
    private final AtomicBoolean closed = new AtomicBoolean();

    private MigrationSourceResolver resolver(boolean nginx, InputStream input) throws IOException {
        scan.setId(71265);
        scan.setSourceType("HTTP");
        scan.setFilename("synthetic.legacy");
        var storage = mock(ImageStorage.class);
        var properties = new ImageProperties();
        if (nginx) {
            var source = mock(NginxArchiveImageSource.class);
            when(source.open(any(PathDO.class))).thenReturn(input);
            return new NginxOnlyMigrationSourceResolver(storage, properties, source);
        }
        when(storage.open(any(PathDO.class))).thenReturn(input);
        return new MigrationSourceResolver(storage, properties);
    }

    @ParameterizedTest
    @CsvSource({"true, 0, 1", "false, 0, 1", "true, 65536, 65537", "false, 65536, 65537"})
    void neverExceedsLimitWhenServerOmitsLength(boolean nginx, long limit, int bytes) throws Exception {
        var resolver = resolver(nginx, stream(bytes, -1));
        ReflectionTestUtils.setField(resolver, "maxSourceBytes", limit);
        assertThatThrownBy(() -> { try (var unexpected = resolver.resolve(scan)) { } })
                .isInstanceOfSatisfying(MigrationSourceResolver.SourceResolutionException.class, error -> {
                    assertThat(error.getMessage()).isEqualTo("SOURCE_SIZE_LIMIT");
                    assertThat(error.isPermanent()).isTrue();
                });
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"true, 65537", "false, 65537", "true, -1", "false, -1"})
    void exactLimitChecksTheEntireStreamAndReleasesItsFile(boolean nginx, long declared) throws Exception {
        byte[] bytes = new byte[65537];
        bytes[65536] = 42;
        var resolver = resolver(nginx, ImageReadStream.withLength(new ByteArrayInputStream(bytes), declared));
        ReflectionTestUtils.setField(resolver, "maxSourceBytes", (long) bytes.length);
        Path file;
        try (var source = resolver.resolve(scan)) {
            file = source.path();
            assertThat(source.sourceSize()).isEqualTo((long) bytes.length);
            assertThat(source.sourceMd5()).isEqualTo(org.apache.commons.codec.digest.DigestUtils.md5Hex(bytes));
            assertThat(Files.readAllBytes(file)).isEqualTo(bytes);
            if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
                assertThat(Files.getPosixFilePermissions(file))
                        .isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            }
        }
        assertThat(file).doesNotExist();
    }

    @ParameterizedTest
    @CsvSource({"true, 0, -1", "false, 0, -1", "true, 4, -1", "false, 4, -1",
            "true, 4, 3", "false, 4, 3", "true, 1, 4", "false, 1, 4"})
    void readinessRejectsEmptyOrExcessiveContent(boolean nginx, int length, long declared) throws Exception {
        var resolver = resolver(nginx, stream(length, declared));
        ReflectionTestUtils.setField(resolver, "maxSourceBytes", 3L);
        assertThat(resolver.canRead(scan)).isFalse();
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void brokenInputCannotLoopOrFinishWithoutProgress(boolean nginx) throws Exception {
        var resolver = resolver(nginx, new ByteArrayInputStream(new byte[1]) {
            @Override public int read(byte[] bytes, int start, int length) {
                if (pos++ > 0) throw new AssertionError("unexpected retry");
                return 0;
            }
            @Override public void close() { closed.set(true); }
        });
        assertThatThrownBy(() -> resolver.resolve(scan))
                .isInstanceOfSatisfying(MigrationSourceResolver.SourceResolutionException.class,
                        error -> assertThat(error.isPermanent()).isFalse());
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "jpeg, ffd8ff00", "png, 89504e470d0a1a0a", "gif, 474946383761", "GIF, 474946383961",
            "bmp, 424d", "tif, 49492a00", "tiff, 4d4d002a", "tif, 49492b00", "tiff, 4d4d002b",
            "webp, 524946460400000057454250"
    })
    void knownNginxHeadersWorkAcrossChunksAndRejectIncompleteBodies(String suffix, String hex) throws Exception {
        byte[] header = java.util.HexFormat.of().parseHex(hex);
        var resolver = resolver(true, new ByteArrayInputStream(header) {
            @Override public int read(byte[] buffer, int start, int length) {
                return super.read(buffer, start, Math.min(1, length));
            }
        });
        scan.setFilename("fixture." + suffix);
        try (var source = resolver.resolve(scan)) {
            assertThat(source.sourceSize()).isEqualTo((long) header.length);
        }
        var broken = resolver(true, new ByteArrayInputStream(header, 0, 1));
        scan.setFilename("fixture." + suffix);
        assertThatThrownBy(() -> { try (var unexpected = broken.resolve(scan)) { } })
                .isInstanceOfSatisfying(MigrationSourceResolver.SourceResolutionException.class, error -> {
                    assertThat(error.getMessage()).isEqualTo("SOURCE_FORMAT_MISMATCH");
                    assertThat(error.isPermanent()).isTrue();
                });
    }

    @ParameterizedTest
    @CsvSource({"true, 3, 3", "false, 3, 3", "true, 17, -1", "false, 17, -1"})
    void validSampleCanBeShortOrLongerThanTheReadinessPrefix(boolean nginx, int bytes, long declared) throws Exception {
        var resolver = resolver(nginx, stream(bytes, declared));
        ReflectionTestUtils.setField(resolver, "maxSourceBytes", (long) bytes);
        assertThat(resolver.canRead(scan)).isTrue();
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void readinessDoesNotRetryAStreamThatMadeNoProgress(boolean nginx) throws Exception {
        var resolver = resolver(nginx, new InputStream() {
            int calls;
            @Override public int read() { throw new AssertionError("unexpected scalar read"); }
            @Override public int read(byte[] bytes, int start, int length) {
                if (calls++ > 0) throw new AssertionError("repeated read without progress");
                return 0;
            }
            @Override public void close() { closed.set(true); }
        });
        assertThat(resolver.canRead(scan)).isFalse();
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void readinessStopsBetweenChunksOnInterruption(boolean nginx) throws Exception {
        var resolver = resolver(nginx, new InputStream() {
            @Override public int read() { throw new AssertionError("unexpected scalar read"); }
            @Override public int read(byte[] bytes, int start, int length) {
                if (Thread.currentThread().isInterrupted()) throw new AssertionError("read after interruption");
                Thread.currentThread().interrupt();
                return 1;
            }
            @Override public void close() { closed.set(true); }
        });
        try {
            assertThat(resolver.canRead(scan)).isFalse();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(closed).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void providerWithoutAResponseIsNotReady(boolean nginx) throws Exception {
        var resolver = resolver(nginx, null);
        assertThat(resolver.canRead(scan)).isFalse();
    }

    private InputStream stream(int bytes, long declared) {
        return ImageReadStream.withLength(new ByteArrayInputStream(new byte[bytes]) {
            @Override public void close() { closed.set(true); }
        }, declared);
    }

    @ParameterizedTest
    @CsvSource({
            "true,  0, -1, SOURCE_EMPTY, false", "false, 0, -1, SOURCE_EMPTY, false",
            "true,  1,  0, SOURCE_EMPTY, false", "false, 1,  0, SOURCE_EMPTY, false",
            "true,  4,  5, SOURCE_LENGTH_MISMATCH, false", "false, 4, 5, SOURCE_LENGTH_MISMATCH, false",
            "true,  4,  3, SOURCE_LENGTH_MISMATCH, false", "false, 4, 3, SOURCE_LENGTH_MISMATCH, false",
            "true,  1, 134217729, SOURCE_SIZE_LIMIT, true", "false, 1, 134217729, SOURCE_SIZE_LIMIT, true"
    })
    void neverReturnsEmptyPartialOrOverBudgetSource(boolean nginx, int bytes, long declared,
                                                    String code, boolean permanent) throws Exception {
        var resolver = resolver(nginx, stream(bytes, declared));
        assertThatThrownBy(() -> { try (var unexpected = resolver.resolve(scan)) { } })
                .isInstanceOfSatisfying(MigrationSourceResolver.SourceResolutionException.class, error -> {
                    assertThat(error.getMessage()).isEqualTo(code);
                    assertThat(error.isPermanent()).isEqualTo(permanent);
                });
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void interruptedEofCannotPublishAValidLookingPrefix(boolean nginx) throws Exception {
        var resolver = resolver(nginx, new ByteArrayInputStream(new byte[30]) {
            @Override public int read(byte[] bytes, int start, int length) {
                int count = super.read(bytes, start, length);
                if (count == -1) Thread.currentThread().interrupt();
                return count;
            }
            @Override public void close() { closed.set(true); }
        });
        try {
            assertThatThrownBy(() -> { try (var unexpected = resolver.resolve(scan)) { } })
                    .isInstanceOfSatisfying(MigrationSourceResolver.SourceResolutionException.class,
                            error -> assertThat(error.isPermanent()).isFalse());
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(closed).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void readinessRejectsTruncatedPrefixAndClosesTheResponse(boolean nginx) throws Exception {
        var resolver = resolver(nginx, stream(4, 7));
        assertThat(resolver.canRead(scan)).isFalse();
        assertThat(closed).isTrue();
    }
}
