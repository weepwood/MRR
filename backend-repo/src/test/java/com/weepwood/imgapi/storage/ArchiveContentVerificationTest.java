package com.weepwood.imgapi.storage;

import com.weepwood.imgapi.entity.PathDO;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ArchiveContentVerificationTest {
    private final PathDO image = new PathDO();
    private final ArchiveImageSource source = mock(ArchiveImageSource.class);
    private final ResolvedImageStorage storage = new ResolvedImageStorage(
            new ArchiveImageSourceResolver(List.of(source)), new SimpleMeterRegistry());

    private void available(InputStream stream) throws IOException {
        when(source.supports(image)).thenReturn(true);
        when(source.describeSource(image)).thenReturn("LOCAL");
        when(source.open(image)).thenReturn(stream);
    }

    @Test
    void verifiesActualBodyAndStoredChecksumWithoutMetadataProbe() throws Exception {
        available(new ByteArrayInputStream("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        image.setFileSize(3L);
        var result = storage.verifyContent(image, "900150983cd24fb0d6963f7d28e17f72");
        assertThat(result.status()).isEqualTo("VERIFIED");
        assertThat(result.bytesRead()).isEqualTo(3);
        assertThat(result.sha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        verify(source, never()).size(image);
    }

    @Test
    void distinguishesUnknownChecksumAndSizeMismatch() throws Exception {
        available(new ByteArrayInputStream(new byte[]{1, 2}));
        assertThat(storage.verifyContent(image, null).status()).isEqualTo("READABLE_NO_BASELINE");
        available(new ByteArrayInputStream(new byte[]{1, 2}));
        image.setFileSize(1L);
        assertThat(storage.verifyContent(image, null).status()).isEqualTo("SIZE_MISMATCH");
    }

    @Test
    void bodyFailureNeverReportsVerifiedAndDoesNotExposePath() throws Exception {
        available(new InputStream() {
            @Override public int read() throws IOException { throw new IOException("synthetic-private-path"); }
        });
        var result = storage.verifyContent(image, null);
        assertThat(result.status()).isEqualTo("READ_FAILED");
        assertThat(result.toString()).doesNotContain("synthetic-private-path");
    }

    @Test
    void boundedReadClosesOversizedBodyWithoutClaimingFullVerification() throws Exception {
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        available(new ByteArrayInputStream(new byte[8 * 1024 * 1024 + 2]) {
            @Override public void close() { closed.set(true); }
        });
        var result = storage.verifyContent(image, null);
        assertThat(result.status()).isEqualTo("BUDGET_EXCEEDED");
        assertThat(result.bytesRead()).isEqualTo(8L * 1024 * 1024 + 1);
        assertThat(result.sha256()).isEmpty();
        assertThat(closed).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {0, 2, 4})
    void actualStreamLengthMustMatchEvenWhenStoredSizeAndChecksumMatch(long declared) throws Exception {
        image.setFileSize(3L);
        available(ImageReadStream.withLength(new ByteArrayInputStream(new byte[]{97, 98, 99}), declared));
        var result = storage.verifyContent(image, "900150983cd24fb0d6963f7d28e17f72");
        assertThat(result.status()).isEqualTo("SIZE_MISMATCH");
        assertThat(result.bytesRead()).isEqualTo(3L);
        verify(source, never()).size(any());
    }

    @Test
    void exactStreamLengthTakesAnUnknownStoredSizeThroughVerification() throws Exception {
        available(ImageReadStream.withLength(new ByteArrayInputStream(new byte[]{97,98,99}), 3L));
        image.setFileSize(0L);
        assertThat(storage.verifyContent(image, "900150983cd24fb0d6963f7d28e17f72").status()).isEqualTo("VERIFIED");
        verify(source, never()).size(any());
    }

    @Test
    void noConfiguredSourceProvidesNoEvidenceOfMissingOrTimedOutFiles() throws IOException {
        var resolver = mock(ArchiveImageSourceResolver.class);
        when(resolver.resolveCandidates(image)).thenReturn(List.of());
        var chain = new ResolvedImageStorage(resolver, new SimpleMeterRegistry());
        assertThat(chain.verifyContent(image, null)).isEqualTo(
                new ResolvedImageStorage.ContentVerification("SOURCE_UNAVAILABLE", 0L, ""));
    }

    @Test
    void aReadFailureWithTheInterruptFlagSetCannotBeReportedAsAnOrdinaryFault() throws Exception {
        available(new InputStream() {
            @Override public int read() throws IOException {
                Thread.currentThread().interrupt();
                throw new IOException("synthetic read failure");
            }
        });
        try {
            assertThat(storage.verifyContent(image, null)).isEqualTo(
                    new ResolvedImageStorage.ContentVerification("INTERRUPTED", 0L, ""));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void unknownStreamLengthDoesNotPreventReadingToTheEnd() throws Exception {
        available(ImageReadStream.withLength(new ByteArrayInputStream(new byte[]{97, 98, 99}), -1));
        assertThat(storage.verifyContent(image, "900150983CD24FB0D6963F7D28E17F72").status()).isEqualTo("VERIFIED");
    }

    @Test
    void exhaustedTimeoutAttemptsAreNotReportedAsMissingOrGenericUnavailable() throws Exception {
        var other = mock(ArchiveImageSource.class);
        for (var candidate : List.of(source, other)) {
            when(candidate.supports(image)).thenReturn(true);
            when(candidate.describeSource(image)).thenReturn("HTTP");
        }
        when(source.open(image)).thenThrow(new java.net.SocketTimeoutException("synthetic"));
        when(other.open(image)).thenThrow(new SourceHttpStatusException("HTTP", 504));
        var chain = new ResolvedImageStorage(new ArchiveImageSourceResolver(List.of(source, other)), new SimpleMeterRegistry());
        assertThat(chain.verifyContent(image, null)).isEqualTo(new ResolvedImageStorage.ContentVerification("TIMEOUT", 0, ""));
        verify(other).open(image);
        doReturn(new ByteArrayInputStream(new byte[]{1})).when(other).open(image);
        assertThat(chain.verifyContent(image, null).status()).isEqualTo("READABLE_NO_BASELINE");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"open", "read", "wrapped", "after-read"})
    void interruptionIsRestoredAndPartialBytesAreAccountedFor(String scenario) throws Exception {
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        available(new InputStream() {
            @Override public int read() { throw new AssertionError("expected bounded bulk read"); }
            @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                if ("wrapped".equals(scenario)) throw new IOException("synthetic", new InterruptedException());
                if ("read".equals(scenario)) throw new java.nio.channels.ClosedByInterruptException();
                bytes[offset] = 7;
                Thread.currentThread().interrupt();
                return 1;
            }
            @Override public void close() { closed.set(true); }
        });
        if ("open".equals(scenario)) doThrow(new java.nio.channels.ClosedByInterruptException()).when(source).open(image);
        try {
            var result = storage.verifyContent(image, null);
            boolean interrupted = Thread.interrupted();
            assertThat(result.status()).isEqualTo("INTERRUPTED");
            assertThat(interrupted).isTrue();
            assertThat(result.bytesRead()).isEqualTo("after-read".equals(scenario) ? 1L : 0L);
            assertThat(result.sha256()).isEmpty();
            assertThat(closed.get()).isEqualTo(!"open".equals(scenario));
        } finally {
            Thread.interrupted();
        }
        doReturn(new ByteArrayInputStream(new byte[]{1})).when(source).open(image);
        assertThat(storage.verifyContent(image, null).status()).isEqualTo("READABLE_NO_BASELINE");
    }

    @Test
    void bodyTimeoutReleasesThePermitWithoutPublishingAPartialDigest() throws Exception {
        available(new InputStream() {
            private boolean started;
            @Override public int read() { throw new AssertionError("expected bounded bulk read"); }
            @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                if (started) throw new java.net.SocketTimeoutException();
                started = true;
                assertThat(storage.verifyContent(image, null).status()).isEqualTo("BUSY");
                bytes[offset] = 7;
                return 1;
            }
        });
        assertThat(storage.verifyContent(image, null)).isEqualTo(
                new ResolvedImageStorage.ContentVerification("TIMEOUT", 1L, ""));
        doReturn(new ByteArrayInputStream(new byte[0])).when(source).open(image);
        assertThat(storage.verifyContent(image, null).status()).isEqualTo("EMPTY");
    }

    @Test
    void mixedFailuresHaveNoSingleConclusion() throws Exception {
        var other = mock(ArchiveImageSource.class);
        var resolver = mock(ArchiveImageSourceResolver.class);
        when(resolver.resolveCandidates(image)).thenReturn(List.of(source, other));
        when(source.describeSource(image)).thenReturn("LOCAL");
        when(source.open(image)).thenThrow(new FileNotFoundException());
        when(other.describeSource(image)).thenReturn("HTTP");
        when(other.open(image)).thenThrow(new java.net.SocketTimeoutException());
        var chain = new ResolvedImageStorage(resolver, new SimpleMeterRegistry());
        assertThat(chain.verifyContent(image, null).status()).isEqualTo("SOURCE_UNAVAILABLE");
    }

    @Test
    void aBodyThatCannotAdvanceIsClosedWithoutBusyLooping() throws Exception {
        var stream = mock(InputStream.class);
        available(stream);
        assertThat(storage.verifyContent(image, null).status()).isEqualTo("READ_FAILED");
        verify(stream).read(any(byte[].class), anyInt(), anyInt());
        verify(stream).close();
    }

    @Test
    void missingOrUnreadableIsNotConfusedWithBodyCorruption() throws Exception {
        when(source.supports(image)).thenReturn(true);
        when(source.describeSource(image)).thenReturn("LOCAL");
        when(source.open(image)).thenThrow(new FileNotFoundException("synthetic-private-path"));
        var result = storage.verifyContent(image, null);
        assertThat(result.status()).isEqualTo("MISSING_OR_UNREADABLE");
        assertThat(result.toString()).doesNotContain("synthetic-private-path");
    }
}
