package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.impl.MigrationSourceResolver;
import com.weepwood.imgapi.service.impl.NginxOnlyMigrationSourceResolver;
import com.weepwood.imgapi.storage.ImageStorage;
import com.weepwood.imgapi.storage.NginxArchiveImageSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OSS 迁移强制 Nginx 来源测试")
class NginxOnlyMigrationSourceResolverTest {

    @Mock
    private ImageStorage imageStorage;
    @Mock
    private ImageProperties imageProperties;
    @Mock
    private NginxArchiveImageSource nginxSource;

    @Test
    @DisplayName("只通过 Nginx 获取图片并在上传后删除临时文件")
    void materializesNginxStreamOnly() throws Exception {
        Scan scan = scan();
        when(nginxSource.open(any(PathDO.class)))
                .thenReturn(new ByteArrayInputStream(new byte[]{(byte)0xff,(byte)0xd8,(byte)0xff,(byte)0xd9}));
        MigrationSourceResolver resolver = new NginxOnlyMigrationSourceResolver(
                imageStorage, imageProperties, nginxSource);

        Path materialized;
        try (MigrationSourceResolver.ResolvedSource resolved = resolver.resolve(scan)) {
            materialized = resolved.path();
            assertThat(resolved.description()).isEqualTo("NGINX:scan:1");
            assertThat(resolved.temporary()).isTrue();
            assertThat(Files.readAllBytes(materialized)).containsExactly((byte)0xff,(byte)0xd8,(byte)0xff,(byte)0xd9);
            assertThat(resolved.sourceSize()).isEqualTo(4L);
            assertThat(resolved.sourceMd5()).isEqualTo(org.apache.commons.codec.digest.DigestUtils.md5Hex(Files.readAllBytes(materialized)));
        }

        assertThat(materialized).doesNotExist();
        verify(nginxSource).open(new PathDO(1, "25.03.15", "0013.jpg", "605746", "00789124", "00123456",
                null, null, null, null, null));
        verify(imageStorage, never()).open(any(PathDO.class));
    }

    @Test
    @DisplayName("Nginx 404 视为永久缺失")
    void nginx404IsPermanent() throws Exception {
        when(nginxSource.open(any(PathDO.class)))
                .thenThrow(new IOException("Nginx 图片服务返回状态码 404"));
        MigrationSourceResolver resolver = new NginxOnlyMigrationSourceResolver(
                imageStorage, imageProperties, nginxSource);

        assertThatThrownBy(() -> resolver.resolve(scan()))
                .isInstanceOfSatisfying(
                        MigrationSourceResolver.SourceResolutionException.class,
                        exception -> assertThat(exception.isPermanent()).isTrue());
    }

    @Test
    @DisplayName("Nginx 超时保留为可重试故障")
    void nginxTimeoutIsRetryable() throws Exception {
        when(nginxSource.open(any(PathDO.class)))
                .thenThrow(new SocketTimeoutException("timeout"));
        MigrationSourceResolver resolver = new NginxOnlyMigrationSourceResolver(
                imageStorage, imageProperties, nginxSource);

        assertThatThrownBy(() -> resolver.resolve(scan()))
                .isInstanceOfSatisfying(
                        MigrationSourceResolver.SourceResolutionException.class,
                        exception -> assertThat(exception.isPermanent()).isFalse());
    }

    @Test
    void readinessRejectsHtmlInsteadOfTreatingAnyNonemptyBodyAsImage() throws Exception {
        when(nginxSource.open(any(PathDO.class))).thenReturn(new ByteArrayInputStream("<html>login</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var resolver=new NginxOnlyMigrationSourceResolver(imageStorage,imageProperties,nginxSource);
        assertThat(resolver.canRead(scan())).isFalse();
    }

    @Test
    void readinessRejectsKnownLengthPrematureEofEvenWithValidHeader() throws Exception {
        byte[] header={(byte)0xff,(byte)0xd8,(byte)0xff,(byte)0xd9};
        var stream=org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                com.weepwood.imgapi.storage.ImageReadStream.class,"withLength",new ByteArrayInputStream(header),20L);
        when(nginxSource.open(any(PathDO.class))).thenReturn((java.io.InputStream)stream);
        var resolver=new NginxOnlyMigrationSourceResolver(imageStorage,imageProperties,nginxSource);
        assertThat(resolver.canRead(scan())).isFalse();
    }

    @Test
    void readinessAcceptsCompleteShortResponseAndBoundedLongPrefix() throws Exception {
        byte[] header={(byte)0xff,(byte)0xd8,(byte)0xff,(byte)0xd9};
        var shortStream=(java.io.InputStream)org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                com.weepwood.imgapi.storage.ImageReadStream.class,"withLength",new ByteArrayInputStream(header),4L);
        byte[] longer=java.util.Arrays.copyOf(header,32);
        var longStream=(java.io.InputStream)org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                com.weepwood.imgapi.storage.ImageReadStream.class,"withLength",new ByteArrayInputStream(longer),32L);
        when(nginxSource.open(any(PathDO.class))).thenReturn(shortStream,longStream);
        var resolver=new NginxOnlyMigrationSourceResolver(imageStorage,imageProperties,nginxSource);
        assertThat(resolver.canRead(scan())).isTrue();
        assertThat(resolver.canRead(scan())).isTrue();
    }

    @Test
    void rejectsMissingIdentityBeforeOpeningAnySource() throws Exception {
        var resolver = new NginxOnlyMigrationSourceResolver(imageStorage, imageProperties, nginxSource);
        Scan missing = scan();
        missing.setId(null);
        assertThat(resolver.canRead(null)).isFalse();
        assertThatThrownBy(() -> resolver.resolve(missing)).isInstanceOf(IOException.class);
        verify(nginxSource, never()).open(any(PathDO.class));
        verify(imageStorage, never()).open(any(PathDO.class));
    }

    @Test
    void normalizedSuffixPreservesHeaderChecksAndLegacyFallback() throws Exception {
        var resolver = new NginxOnlyMigrationSourceResolver(imageStorage, imageProperties, nginxSource);
        when(nginxSource.open(any(PathDO.class))).thenAnswer(call -> new ByteArrayInputStream(new byte[]{1, 2, 3}));
        Scan scan = scan();
        scan.setFilename("fixture.JpG  ");
        assertThat(resolver.canRead(scan)).isFalse();
        scan.setFilename("fixture.legacy");
        try (var source = resolver.resolve(scan)) {
            assertThat(source.path().getFileName().toString()).endsWith(".legacy");
        }
        scan.setFilename("fixture.invalid-extension");
        try (var source = resolver.resolve(scan)) {
            assertThat(source.path().getFileName().toString()).endsWith(".bin");
        }
    }

    private Scan scan() {
        Scan scan = new Scan();
        scan.setId(1);
        scan.setSjh("00123456");
        scan.setBah("00789124");
        scan.setBrxh("605746");
        scan.setFolder("25.03.15");
        scan.setFilename("0013.jpg");
        scan.setUploadFlag(1);
        return scan;
    }
}
