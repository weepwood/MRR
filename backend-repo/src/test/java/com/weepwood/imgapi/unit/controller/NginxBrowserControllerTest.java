package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.controller.NginxBrowserController;
import com.weepwood.imgapi.service.NginxBrowserService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.async.WebAsyncUtils;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class NginxBrowserControllerTest {
    private final NginxBrowserService service = mock(NginxBrowserService.class);
    private final NginxBrowserController controller = new NginxBrowserController(service);
    private final AtomicInteger closes = new AtomicInteger();

    private void remote(String name) {
        var stream = new ByteArrayInputStream(new byte[]{1,2,3}) {
            @Override public void close() { closes.incrementAndGet(); }
        };
        when(service.openFile("default","synthetic.jpg")).thenReturn(
                new NginxBrowserService.RemoteFile(stream,"image/jpeg",3,name,null,null));
    }

    @Test void rejectedAsyncTaskClosesUnclaimedUpstreamExactlyOnce() throws Exception {
        remote("synthetic.jpg");
        var request = new MockHttpServletRequest("GET","/file");
        request.setAsyncSupported(true);
        var response = controller.openFile("default","synthetic.jpg",request);
        var manager = WebAsyncUtils.getAsyncManager(request);
        manager.setAsyncWebRequest(WebAsyncUtils.createAsyncWebRequest(request,new MockHttpServletResponse()));
        manager.setTaskExecutor(new org.springframework.core.task.AsyncTaskExecutor() {
            @Override public void execute(Runnable task) { throw new org.springframework.core.task.TaskRejectedException("synthetic rejection"); }
        });
        manager.startCallableProcessing(() -> { response.getBody().writeTo(new ByteArrayOutputStream()); return null; });
        assertThat(manager.getConcurrentResult()).isInstanceOf(org.springframework.core.task.TaskRejectedException.class);
        request.getAsyncContext().complete();
        assertThat(closes.get()).isEqualTo(1);
    }

    @Test void failedResponsePreparationClosesAlreadyOpenedUpstream() throws Exception {
        var remote = mock(NginxBrowserService.RemoteFile.class);
        when(remote.inputStream()).thenReturn(new ByteArrayInputStream(new byte[]{1}) {
            @Override public void close() { closes.incrementAndGet(); }
        });
        when(remote.fileName()).thenThrow(new IllegalStateException("synthetic response preparation failure"));
        when(service.openFile("default","synthetic.jpg")).thenReturn(remote);
        var response=controller.openFile("default","synthetic.jpg",new MockHttpServletRequest());
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(closes.get()).isEqualTo(1);
    }

    @Test void successfulBodyAndClientWriteFailureCloseUpstream() throws Exception {
        remote("synthetic.jpg");
        var response=controller.openFile("default","synthetic.jpg",new MockHttpServletRequest());
        var output=new ByteArrayOutputStream();response.getBody().writeTo(output);
        assertThat(output.toByteArray()).containsExactly((byte)1,(byte)2,(byte)3);
        assertThat(closes.get()).isEqualTo(1);
        remote("synthetic.jpg");
        var failed=controller.openFile("default","synthetic.jpg",new MockHttpServletRequest());
        assertThatThrownBy(()->failed.getBody().writeTo(new java.io.OutputStream(){
            @Override public void write(int b) throws IOException { throw new IOException("synthetic disconnect"); }
        })).isInstanceOf(IOException.class);
        assertThat(closes.get()).isEqualTo(2);
    }

    @Test void imageResponsesCarryPrivateNoStoreAndNoSniffHeaders() {
        remote("synthetic.jpg");
        var response = controller.openFile("default", "synthetic.jpg", new MockHttpServletRequest());
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store");
        assertThat(response.getHeaders().getFirst("Pragma")).isEqualTo("no-cache");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeaders().getContentType()).isEqualTo(org.springframework.http.MediaType.IMAGE_JPEG);
        assertThat(response.getHeaders().getContentDisposition().getType()).isEqualTo("inline");
    }

    @Test void scriptableUpstreamTypesAreDowngradedToAttachment() {
        var stream = new ByteArrayInputStream(new byte[]{1});
        when(service.openFile("default", "synthetic.html")).thenReturn(
                new NginxBrowserService.RemoteFile(stream, "text/html; charset=utf-8", 1, "synthetic.html", null, null));
        var response = controller.openFile("default", "synthetic.html", new MockHttpServletRequest());
        assertThat(response.getHeaders().getContentType())
                .isEqualTo(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM);
        assertThat(response.getHeaders().getContentDisposition().getType()).isEqualTo("attachment");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store");
    }

    @Test void plainTextStaysInlineWhileSvgIsDowngraded() {
        when(service.openFile("default", "note.txt")).thenReturn(
                new NginxBrowserService.RemoteFile(new ByteArrayInputStream(new byte[]{1}),
                        "text/plain; charset=utf-8", 1, "note.txt", null, null));
        var text = controller.openFile("default", "note.txt", new MockHttpServletRequest());
        assertThat(text.getHeaders().getContentType().getType()).isEqualTo("text");
        assertThat(text.getHeaders().getContentType().getSubtype()).isEqualTo("plain");
        assertThat(text.getHeaders().getContentType().getCharset()).isEqualTo(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(text.getHeaders().getContentDisposition().getType()).isEqualTo("inline");

        when(service.openFile("default", "icon.svg")).thenReturn(
                new NginxBrowserService.RemoteFile(new ByteArrayInputStream(new byte[]{1}),
                        "image/svg+xml", 1, "icon.svg", null, null));
        var svg = controller.openFile("default", "icon.svg", new MockHttpServletRequest());
        assertThat(svg.getHeaders().getContentType())
                .isEqualTo(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM);
        assertThat(svg.getHeaders().getContentDisposition().getType()).isEqualTo("attachment");
        assertThat(svg.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test void errorResponsesAlsoDisableCachingAndSniffing() {
        when(service.openFile("default", "bad")).thenThrow(new IllegalArgumentException("非法路径"));
        var response = controller.openFile("default", "bad", new MockHttpServletRequest());
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }
}
