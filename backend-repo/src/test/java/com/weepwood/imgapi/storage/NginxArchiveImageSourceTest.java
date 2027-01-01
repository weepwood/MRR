package com.weepwood.imgapi.storage;

import com.weepwood.imgapi.config.ArchiveImageSourceProperties;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.service.ImageUrlService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NginxArchiveImageSourceTest {

    private static final String IMAGE_URL =
            "http://127.0.0.1:8005/ba-img-01/24.04/24.04.07/666666-00789124/0013.jpg";

    @Mock
    private ImageUrlService imageUrlService;

    @Mock
    private HttpClient client;

    @Test
    void springDestructionShutsDownOwnedClientAndRejectsNewNetworkReads() throws Exception {
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            var source = new NginxArchiveImageSource(imageUrlService, imageProperties(),
                    new ArchiveImageSourceProperties(), client);
            context.registerBean(NginxArchiveImageSource.class, () -> source);
            context.refresh();
            context.close();
            verify(client).shutdownNow();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.open(image())).isInstanceOf(java.io.IOException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.size(image())).isInstanceOf(java.io.IOException.class);
            source.close();
            org.mockito.Mockito.verifyNoMoreInteractions(client);
        }
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void readsLegacyImageFromConfiguredNginxServerWithBasicAuth() throws Exception {
        ImageProperties imageProperties = imageProperties();
        ArchiveImageSourceProperties sourceProperties = new ArchiveImageSourceProperties();
        PathDO image = image();
        when(imageUrlService.buildImageUrl(image)).thenReturn(IMAGE_URL);

        HttpResponse<java.io.InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(java.util.Map.of(), (a, b) -> true));
        when(response.body()).thenReturn(stream("nginx-image"));
        doReturn(response).when(client).send(
                any(HttpRequest.class),
                any(HttpResponse.BodyHandler.class));

        NginxArchiveImageSource source = new NginxArchiveImageSource(
                imageUrlService, imageProperties, sourceProperties, client);

        assertThat(source.supports(image)).isTrue();
        try (var input = source.open(image)) {
            assertThat(input.readAllBytes()).isEqualTo("nginx-image".getBytes(StandardCharsets.UTF_8));
        }

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
        HttpRequest request = requestCaptor.getValue();
        assertThat(request.uri().toString()).isEqualTo(IMAGE_URL);
        assertThat(request.method()).isEqualTo("GET");
        assertThat(request.headers().firstValue("Authorization")).contains(
                "Basic " + Base64.getEncoder().encodeToString(
                        "br_admin:secret".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void fallsBackToBackendLocalFileOnlyAfterNginxReadFails() throws Exception {
        ImageProperties imageProperties = imageProperties();
        ArchiveImageSourceProperties sourceProperties = new ArchiveImageSourceProperties();
        PathDO image = image();
        when(imageUrlService.buildImageUrl(image)).thenReturn(IMAGE_URL);

        HttpResponse<java.io.InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(404);
        when(response.body()).thenReturn(stream("not-found"));
        doReturn(response).when(client).send(
                any(HttpRequest.class),
                any(HttpResponse.BodyHandler.class));

        NginxArchiveImageSource nginxSource = new NginxArchiveImageSource(
                imageUrlService, imageProperties, sourceProperties, client);
        LocalImageStorage localStorage = mock(LocalImageStorage.class);
        when(localStorage.open(image)).thenReturn(stream("local-image"));
        LocalArchiveImageSource localSource = new LocalArchiveImageSource(localStorage, sourceProperties);
        ArchiveImageSourceResolver resolver = new ArchiveImageSourceResolver(List.of(nginxSource, localSource));
        ResolvedImageStorage storage = new ResolvedImageStorage(resolver, new SimpleMeterRegistry());

        try (var input = storage.open(image)) {
            assertThat(input.readAllBytes()).isEqualTo("local-image".getBytes(StandardCharsets.UTF_8));
        }

        verify(localStorage).open(image);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void diagnosticsUsesAuthenticatedAdapterAndClassifiesForbiddenWithoutLeakingUrl() throws Exception {
        PathDO image = image();
        when(imageUrlService.buildImageUrl(image)).thenReturn(IMAGE_URL);
        HttpResponse<java.io.InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(403);
        var input = mock(java.io.InputStream.class);
        when(response.body()).thenReturn(input);
        doReturn(response).when(client).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
        var source = new NginxArchiveImageSource(imageUrlService, imageProperties(),
                new ArchiveImageSourceProperties(), client);
        var storage = new ResolvedImageStorage(new ArchiveImageSourceResolver(List.of(source)), new SimpleMeterRegistry());

        var probe = storage.probe(image);
        assertThat(probe.available()).isFalse();
        assertThat(probe.attempts()).containsExactly(new ResolvedImageStorage.SourceAttempt("NGINX", false, "ACCESS_DENIED"));
        assertThat(probe.toString()).doesNotContain(IMAGE_URL, "secret");
        verify(input).close();
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(captor.getValue().headers().firstValue("Authorization")).isPresent();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void completeHeadPreservesLengthAndRejectedBodyCannotMaskItsStatus() throws Exception {
        var image = image();
        when(imageUrlService.buildImageUrl(image)).thenReturn(IMAGE_URL);
        HttpResponse<Void> head = mock(HttpResponse.class);
        when(head.statusCode()).thenReturn(200);
        when(head.headers()).thenReturn(java.net.http.HttpHeaders.of(
                java.util.Map.of("Content-Length", List.of("321")), (key, value) -> true));
        HttpResponse<java.io.InputStream> partial = mock(HttpResponse.class);
        when(partial.statusCode()).thenReturn(206);
        var input = mock(java.io.InputStream.class);
        var failure = new java.io.IOException("synthetic close");
        org.mockito.Mockito.doThrow(failure).when(input).close();
        when(partial.body()).thenReturn(input);
        doReturn(head, partial, head).when(client).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
        var source = new NginxArchiveImageSource(imageUrlService, imageProperties(), new ArchiveImageSourceProperties(), client);
        assertThat(source.size(image)).isEqualTo(321L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.open(image))
                .isInstanceOfSatisfying(SourceHttpStatusException.class, error -> {
                    assertThat(error.statusCode()).isEqualTo(206);
                    assertThat(error.getSuppressed()).containsExactly(failure);
                });
        verify(input).close();
        assertThat(source.size(image)).isEqualTo(321L);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void rangeHeadersOnAnApparentlySuccessfulResponseCannotSupplyAFullImage() throws Exception {
        PathDO image = image();
        when(imageUrlService.buildImageUrl(image)).thenReturn(IMAGE_URL);
        HttpResponse<java.io.InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(java.util.Map.of(
                "Content-Range", List.of("bytes 0-1/20"), "Content-Length", List.of("2")), (k, v) -> true));
        var input = mock(java.io.InputStream.class);
        when(response.body()).thenReturn(input);
        doReturn(response).when(client).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
        var source = new NginxArchiveImageSource(imageUrlService, imageProperties(), new ArchiveImageSourceProperties(), client);
        org.junit.jupiter.api.Assertions.assertAll(
                () -> assertThat(source.size(image)).isEqualTo(-1L),
                () -> org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.open(image)).isInstanceOf(java.io.IOException.class),
                () -> verify(input).close());
    }

    @Test
    @SuppressWarnings({"unchecked","rawtypes"})
    void rejectsUnrequestedPartialResponse() throws Exception {
        PathDO image=image();
        when(imageUrlService.buildImageUrl(image)).thenReturn(IMAGE_URL);
        HttpResponse<java.io.InputStream> response=mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(206);
        var input=mock(java.io.InputStream.class);
        when(response.body()).thenReturn(input);
        doReturn(response).when(client).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        var source=new NginxArchiveImageSource(imageUrlService,imageProperties(),new ArchiveImageSourceProperties(),client);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->source.open(image))
            .isInstanceOf(SourceHttpStatusException.class);
        verify(input).close();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"empty","short","long","oversize","html"})
    void migrationRejectsInvalidSourceBeforeUpload(String scenario)throws Exception{
        var nginx=mock(NginxArchiveImageSource.class);
        var resolver=new com.weepwood.imgapi.service.impl.NginxOnlyMigrationSourceResolver(mock(com.weepwood.imgapi.storage.ImageStorage.class),imageProperties(),nginx);
        var scan=new com.weepwood.imgapi.entity.Scan();
        scan.setId(1234567);scan.setFilename("synthetic.jpg");
        byte[] valid={(byte)255,(byte)216,(byte)255,(byte)217};
        byte[] payload=switch(scenario){
            case "empty"->new byte[0];
            case "html"->"<html>login</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            default->valid;
        };
        long declared=switch(scenario){case "short"->5;case "long"->3;case "oversize"->-1;default->payload.length;};
        if(scenario.equals("oversize"))org.springframework.test.util.ReflectionTestUtils.setField(resolver,"maxSourceBytes",3L);
        when(nginx.open(any(PathDO.class))).thenReturn(ImageReadStream.withLength(new ByteArrayInputStream(payload),declared));
        String code=switch(scenario){case "empty"->"SOURCE_EMPTY";case "short","long"->"SOURCE_LENGTH_MISMATCH";case "oversize"->"SOURCE_SIZE_LIMIT";default->"SOURCE_FORMAT_MISMATCH";};
        org.assertj.core.api.Assertions.assertThatThrownBy(()->resolver.resolve(scan))
            .isInstanceOfSatisfying(com.weepwood.imgapi.service.impl.MigrationSourceResolver.SourceResolutionException.class,e->{
                assertThat(e.getCause().getMessage()).isEqualTo(code);
                assertThat(e.isPermanent()).isEqualTo(scenario.equals("oversize")||scenario.equals("html"));
            });
        try(var files=java.nio.file.Files.list(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"),"mrr-oss-migration-private"))){
            assertThat(files.noneMatch(path->path.getFileName().toString().startsWith("scan-1234567-"))).isTrue();
        }
    }

    @Test
    void sizeUsesCachedMetadataAndRejectsInvalidUrlsBeforeHttp() throws Exception {
        var config = imageProperties();
        config.setUrl("https://example.invalid");
        config.setServerUrlBa02("https://bad url");
        var source = new NginxArchiveImageSource(imageUrlService, config, new ArchiveImageSourceProperties(), client);
        var file = image();
        file.setFileSize(0L);
        assertThat(source.size(file)).isZero();
        assertThat(source.supports(null)).isFalse();
        file.setSourceType("UNKNOWN");
        assertThat(source.supports(file)).isFalse();
        file.setSourceType("AUTO");
        file.setFileSize(null);
        when(imageUrlService.buildImageUrl(file)).thenReturn("", "file:///tmp", "https://outside.invalid/path");
        for (int i = 0; i < 3; i++) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.size(file)).isInstanceOf(java.io.IOException.class);
        }
        assertThat(source.runtimeSnapshot().toString()).doesNotContain("0013.jpg");
        org.mockito.Mockito.verifyNoInteractions(client);
    }

    private ImageProperties imageProperties() {
        ImageProperties properties = new ImageProperties();
        properties.setUrl("http://127.0.0.1:8005/ba-img");
        properties.setServerUrlDefault("http://127.0.0.1:8005/ba-img-00");
        properties.setServerUrlBa01("http://127.0.0.1:8005/ba-img-01");
        properties.setServerUrlBa02("http://127.0.0.1:8005/ba-img-02");
        properties.setServerUrlBa03("http://127.0.0.1:8005/ba-img-03");
        properties.setUsername("br_admin");
        properties.setPassword("secret");
        return properties;
    }

    private PathDO image() {
        return new PathDO(
                13,
                "24.04.07",
                "0013.jpg",
                "666666",
                "00789124",
                null,
                "AUTO",
                null,
                null,
                null,
                null);
    }

    private ByteArrayInputStream stream(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }
}
