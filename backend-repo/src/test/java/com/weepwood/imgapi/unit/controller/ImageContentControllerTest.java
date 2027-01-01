package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.ArchiveAccessAttributes;
import com.weepwood.imgapi.controller.ImageContentController;
import com.weepwood.imgapi.service.ImageContentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@DisplayName("ImageContentController 内部影像内容接口测试")
@ExtendWith(MockitoExtension.class)
class ImageContentControllerTest {

    @Mock
    private ImageContentService imageContentService;

    private ImageContentController controller;

    @BeforeEach
    void setUp() {
        controller = new ImageContentController(imageContentService);
    }

    @Test
    @DisplayName("以私有禁缓存响应逐块输出并关闭上游流")
    void streamsPrivateNoStoreContentAndClosesSource() throws Exception {
        byte[] payload = new byte[]{1, 2, 3, 4, 5};
        TrackingInputStream input = new TrackingInputStream(payload);
        when(imageContentService.open(12)).thenReturn(new ImageContentService.ImageContent(
                input,
                "病案首页-01.jpg",
                MediaType.IMAGE_JPEG,
                (long) payload.length
        ));

        ResponseEntity<StreamingResponseBody> response = controller.getContent(12);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(response.getHeaders().getContentLength()).isEqualTo(payload.length);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store");
        assertThat(response.getHeaders().getFirst(HttpHeaders.PRAGMA)).isEqualTo("no-cache");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeaders().getContentDisposition().getType()).isEqualTo("inline");
        assertThat(response.getHeaders().getContentDisposition().getFilename())
                .isEqualTo("病案首页-01.jpg");

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertThat(response.getBody()).isNotNull();
        response.getBody().writeTo(output);

        assertThat(output.toByteArray()).containsExactly(payload);
        assertThat(input.isClosed()).isTrue();
    }

    @Test
    @DisplayName("把影像所属病案绑定为本次请求的审计目标")
    void bindsArchiveAuditTargetToCurrentRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/img/content/14");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            when(imageContentService.open(14)).thenReturn(new ImageContentService.ImageContent(
                    new ByteArrayInputStream(new byte[]{1}),
                    "image-14.jpg",
                    MediaType.IMAGE_JPEG,
                    1L,
                    "00789508:12345678"
            ));

            controller.getContent(14);

            assertThat(request.getAttribute(ArchiveAccessAttributes.AUDIT_TARGET)).isEqualTo("00789508:12345678");
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @DisplayName("未知文件大小时不发送错误的 Content-Length")
    void omitsContentLengthWhenUnknown() {
        when(imageContentService.open(13)).thenReturn(new ImageContentService.ImageContent(
                new ByteArrayInputStream(new byte[]{9}),
                "image-13",
                MediaType.APPLICATION_OCTET_STREAM,
                null
        ));

        ResponseEntity<StreamingResponseBody> response = controller.getContent(13);

        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_LENGTH)).isNull();
    }

    @Test
    void rejectedAsyncStreamingClosesUnclaimedSource() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/img/content/15");
        request.setAsyncSupported(true);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        TrackingInputStream input = new TrackingInputStream(new byte[]{1});
        when(imageContentService.open(15)).thenReturn(new ImageContentService.ImageContent(
                input, "image.jpg", MediaType.IMAGE_JPEG, 1L));
        try {
            var response = controller.getContent(15);
            var manager = WebAsyncUtils.getAsyncManager(request);
            manager.setAsyncWebRequest(WebAsyncUtils.createAsyncWebRequest(request, new MockHttpServletResponse()));
            manager.setTaskExecutor(new AsyncTaskExecutor() {
                @Override
                public void execute(Runnable task) {
                    throw new TaskRejectedException("synthetic rejection");
                }
            });
            manager.startCallableProcessing(() -> {
                response.getBody().writeTo(new ByteArrayOutputStream());
                return null;
            });
            assertThat(manager.getConcurrentResult()).isInstanceOf(TaskRejectedException.class);
            request.getAsyncContext().complete();
            assertThat(input.isClosed()).isTrue();
            assertThatThrownBy(() -> response.getBody().writeTo(new ByteArrayOutputStream()))
                    .isInstanceOf(IOException.class);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void servesSingleRangeFromRealNasFileWithStaleDatabaseLength() throws Exception {
        var root = java.nio.file.Files.createTempDirectory("mrr-range-test");
        var file = root.resolve("synthetic.jpg");
        java.nio.file.Files.write(file, new byte[]{0, 1, 2, 3, 4, 5});
        var properties = new com.weepwood.imgapi.config.ArchiveImageSourceProperties();
        properties.setNasMaxConcurrency(1);
        properties.setAcquireTimeout(java.time.Duration.ofMillis(100));
        var node = new com.weepwood.imgapi.config.ArchiveImageSourceProperties.NasNode();
        node.setRoot(root.toString());
        properties.setNasNodes(java.util.Map.of("test", node));
        var path = new com.weepwood.imgapi.entity.PathDO();
        path.setSourceType("NAS");
        path.setSourceNode("test");
        path.setSourceRef("synthetic.jpg");
        var source = new com.weepwood.imgapi.storage.NasArchiveImageSource(properties);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/img/content/16");
        request.addHeader("Range", "bytes=2-4");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try (var stream = source.open(path)) {
            when(imageContentService.open(16)).thenReturn(new ImageContentService.ImageContent(
                    stream, "synthetic.jpg", MediaType.IMAGE_JPEG, 999L));
            var response = controller.getContent(16);
            assertThat(response.getStatusCode().value()).isEqualTo(206);
            assertThat(response.getHeaders().getFirst("Content-Range")).isEqualTo("bytes 2-4/6");
            assertThat(response.getHeaders().getContentLength()).isEqualTo(3);
            var out = new ByteArrayOutputStream();
            response.getBody().writeTo(out);
            assertThat(out.toByteArray()).containsExactly((byte) 2, (byte) 3, (byte) 4);
            try (var next = source.open(path)) {
                assertThat(next.read()).isZero();
            }
        } finally {
            RequestContextHolder.resetRequestAttributes();
            java.nio.file.Files.deleteIfExists(file);
            java.nio.file.Files.deleteIfExists(root);
        }
    }

    @Test
    void handlesUnsatisfiableRangeAndIfRangeWithoutLeakingPermit() throws Exception {
        var root = java.nio.file.Files.createTempDirectory("mrr-range-boundaries");
        var file = root.resolve("synthetic.jpg");
        java.nio.file.Files.write(file, new byte[]{0, 1, 2, 3, 4, 5});
        var properties = new com.weepwood.imgapi.config.ArchiveImageSourceProperties();
        properties.setNasMaxConcurrency(1);
        properties.setAcquireTimeout(java.time.Duration.ofMillis(100));
        var node = new com.weepwood.imgapi.config.ArchiveImageSourceProperties.NasNode();
        node.setRoot(root.toString());
        properties.setNasNodes(java.util.Map.of("test", node));
        var path = new com.weepwood.imgapi.entity.PathDO();
        path.setSourceType("NAS");
        path.setSourceNode("test");
        path.setSourceRef("synthetic.jpg");
        var source = new com.weepwood.imgapi.storage.NasArchiveImageSource(properties);
        try {
            // No body task runs for 416; the source must nevertheless release its permit.
            var request = new MockHttpServletRequest("GET", "/api/v1/img/content/16");
            request.addHeader("Range", "bytes=99-100");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            when(imageContentService.open(16)).thenReturn(new ImageContentService.ImageContent(
                    source.open(path), "synthetic.jpg", MediaType.IMAGE_JPEG, 999L));
            var rejected = controller.getContent(16);
            assertThat(rejected.getStatusCode().value()).isEqualTo(416);
            assertThat(rejected.getHeaders().getFirst("Content-Range")).isEqualTo("bytes */6");
            assertThat(rejected.getBody()).isNull();

            request = new MockHttpServletRequest("GET", "/api/v1/img/content/17");
            request.addHeader("Range", "bytes=2-4");
            request.addHeader("If-Range", "\"unverified\"");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            when(imageContentService.open(17)).thenReturn(new ImageContentService.ImageContent(
                    source.open(path), "synthetic.jpg", MediaType.IMAGE_JPEG, 999L));
            var full = controller.getContent(17);
            assertThat(full.getStatusCode().value()).isEqualTo(200);
            assertThat(full.getHeaders().getContentLength()).isEqualTo(6);
            var out = new ByteArrayOutputStream();
            full.getBody().writeTo(out);
            assertThat(out.toByteArray()).containsExactly((byte) 0, (byte) 1, (byte) 2, (byte) 3, (byte) 4, (byte) 5);
        } finally {
            RequestContextHolder.resetRequestAttributes();
            java.nio.file.Files.deleteIfExists(file);
            java.nio.file.Files.deleteIfExists(root);
        }
    }

    @Test
    void ignoresRangeForNonSeekableSourceAndClosesWhenClientWriteFails() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/img/content/18");
        request.addHeader("Range", "bytes=2-4");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        var stream = new TrackingInputStream(new byte[]{0, 1, 2, 3, 4, 5});
        try {
            when(imageContentService.open(18)).thenReturn(new ImageContentService.ImageContent(
                    stream, "synthetic.jpg", MediaType.IMAGE_JPEG, null));
            var response = controller.getContent(18);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().getFirst("Accept-Ranges")).isEqualTo("none");
            assertThat(response.getHeaders().getContentLength()).isEqualTo(-1);
            assertThatThrownBy(() -> response.getBody().writeTo(new java.io.OutputStream() {
                @Override public void write(int value) throws IOException {
                    throw new IOException("synthetic client disconnected");
                }
            })).isInstanceOf(IOException.class);
            assertThat(stream.isClosed()).isTrue();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private static final class TrackingInputStream extends ByteArrayInputStream {
        private boolean closed;

        private TrackingInputStream(byte[] buffer) {
            super(buffer);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }

        private boolean isClosed() {
            return closed;
        }
    }
}
