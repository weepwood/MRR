package com.weepwood.imgapi.storage;

import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.config.ArchiveImageSourceProperties;
import com.weepwood.imgapi.config.OssProperties;
import software.amazon.awssdk.services.s3.model.S3Exception;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResolvedImageStorageFallbackTest {

    @Test
    void sizeFallsBackInOrderAndRetainsAllFailuresWithoutLeakingObjectKeys() throws Exception {
        var image = new PathDO();
        var first = mock(ArchiveImageSource.class);
        var second = mock(ArchiveImageSource.class);
        when(first.supports(image)).thenReturn(true);
        when(second.supports(image)).thenReturn(true);
        when(first.describeSource(image)).thenReturn("OSS");
        when(second.describeSource(image)).thenReturn("LOCAL");
        when(first.size(image)).thenThrow(new IOException("private-key"));
        when(second.size(image)).thenReturn(321L).thenThrow(new IOException("影像文件不存在或不可读: private-path"));
        var registry = new SimpleMeterRegistry();
        var storage = new ResolvedImageStorage(new ArchiveImageSourceResolver(List.of(first, second)), registry);
        assertThat(storage.size(image)).isEqualTo(321L);
        var failure = org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> storage.size(image));
        assertThat(failure.getSuppressed()).hasSize(2);
        assertThat(failure.getMessage()).contains("OSS", "LOCAL").doesNotContain("private-key", "private-path");
        assertThat(registry.find("mrr.archive.image.source.size").counters()).hasSize(3);
    }

    @Test
    void noSourceIsNotMistakenForAnEmptyFile() {
        var storage = new ResolvedImageStorage(new ArchiveImageSourceResolver(List.of()), new SimpleMeterRegistry());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> storage.size(new PathDO()))
                .isInstanceOf(IOException.class).hasMessageContaining("没有可用");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"429,SOURCE_BUSY", "307,REDIRECT_REJECTED", "500,HTTP_ERROR"})
    void probeClassifiesUpstreamStatusWithoutExposingPath(int status, String reason) throws Exception {
        var image = new PathDO();
        var source = mock(ArchiveImageSource.class);
        when(source.supports(image)).thenReturn(true);
        when(source.describeSource(image)).thenReturn("NGINX");
        when(source.open(image)).thenThrow(new SourceHttpStatusException("private-key", status));
        var storage = new ResolvedImageStorage(new ArchiveImageSourceResolver(List.of(source)), new SimpleMeterRegistry());
        assertThat(storage.probe(image).attempts()).containsExactly(new ResolvedImageStorage.SourceAttempt("NGINX", false, reason));
    }

    @Test
    void diagnosticClassifiesOssStatusAndDoesNotExposeObjectKey() throws Exception {
        PathDO image = new PathDO();
        image.setSourceType("OSS");
        image.setSourceRef("synthetic-private-key");
        OssObjectReader reader = mock(OssObjectReader.class);
        when(reader.open("synthetic-private-key")).thenThrow(new IOException("synthetic-private-error",
                S3Exception.builder().statusCode(403).message("synthetic-private-error").build()));
        var source = new OssArchiveImageSource(reader, new ArchiveImageSourceProperties(), new OssProperties());
        var storage = new ResolvedImageStorage(new ArchiveImageSourceResolver(List.of(source)), new SimpleMeterRegistry());

        var probe = storage.probe(image);
        assertThat(probe.available()).isFalse();
        assertThat(probe.attempts()).containsExactly(new ResolvedImageStorage.SourceAttempt("OSS", false, "ACCESS_DENIED"));
        assertThat(probe.toString()).doesNotContain("synthetic-private");
    }

    @Test
    void interruptedSourceMustNotStartAnotherFallback() throws Exception {
        var image = new PathDO();
        var first = mock(ArchiveImageSource.class);
        var second = mock(ArchiveImageSource.class);
        var resolver = mock(ArchiveImageSourceResolver.class);
        when(resolver.resolveCandidates(image)).thenReturn(List.of(first, second));
        when(first.describeSource(image)).thenReturn("NGINX");
        when(first.open(image)).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            throw new IOException("synthetic cancelled", new InterruptedException());
        });
        var storage = new ResolvedImageStorage(resolver, new SimpleMeterRegistry());
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
                try (var ignored = storage.open(image)) {}
            }).isInstanceOf(IOException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            org.mockito.Mockito.verify(second, org.mockito.Mockito.never()).open(image);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void expiredBudgetRejectsLateNasStreamAndReleasesResource() throws Exception {
        var image = new PathDO();
        var source = mock(ArchiveImageSource.class);
        var next = mock(ArchiveImageSource.class);
        var resolver = mock(ArchiveImageSourceResolver.class);
        when(resolver.resolveCandidates(image)).thenReturn(List.of(source, next));
        when(source.describeSource(image)).thenReturn("NAS");
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        when(source.open(image)).thenAnswer(invocation -> {
            Thread.sleep(180);
            return new ByteArrayInputStream(new byte[]{1}) {
                @Override public void close() { closed.set(true); }
            };
        });
        var properties = new ArchiveImageSourceProperties();
        properties.setOpenBudget(java.time.Duration.ofMillis(100));
        var storage = new ResolvedImageStorage(resolver, new SimpleMeterRegistry(), properties);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> storage.open(image))
                .isInstanceOf(SourceOpenBudget.DeadlineExceeded.class);
        assertThat(closed).isTrue();
        org.mockito.Mockito.verify(next, org.mockito.Mockito.never()).open(image);
        // Scope removal: unrelated adapter calls after this request are not poisoned.
        assertThat(SourceOpenBudget.limit(java.time.Duration.ofSeconds(1))).isEqualTo(java.time.Duration.ofSeconds(1));
    }

    @Test
    void fallsBackToTheNextControlledSourceWhenAutoSourceFails() throws Exception {
        PathDO image = new PathDO("25.03.15", "page.jpg", "605746", "00789508");
        image.setSourceType("AUTO");
        ArchiveImageSource oss = mock(ArchiveImageSource.class);
        ArchiveImageSource local = mock(ArchiveImageSource.class);
        when(oss.describeSource(image)).thenReturn("OSS");
        when(local.describeSource(image)).thenReturn("LOCAL");
        when(oss.open(image)).thenThrow(new IOException("object missing"));
        when(local.open(image)).thenReturn(new ByteArrayInputStream(
                "local".getBytes(StandardCharsets.UTF_8)));
        ArchiveImageSourceResolver resolver = mock(ArchiveImageSourceResolver.class);
        when(resolver.resolveCandidates(image)).thenReturn(List.of(oss, local));
        ResolvedImageStorage storage = new ResolvedImageStorage(resolver, new SimpleMeterRegistry());

        try (var input = storage.open(image)) {
            assertThat(input.readAllBytes()).isEqualTo("local".getBytes(StandardCharsets.UTF_8));
        }
    }
}
