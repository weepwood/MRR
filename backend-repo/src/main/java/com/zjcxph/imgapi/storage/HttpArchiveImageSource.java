package com.zjcxph.imgapi.storage;

import com.zjcxph.imgapi.config.ArchiveImageSourceProperties;
import com.zjcxph.imgapi.entity.PathDO;
import jakarta.annotation.PreDestroy;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Component
@Order(20)
public class HttpArchiveImageSource implements ArchiveImageSource {

    private final ArchiveImageSourceProperties properties;
    private final SourcePermitGuard permitGuard;
    private final java.util.concurrent.ConcurrentHashMap<String, NetworkSourceCircuit> circuits = new java.util.concurrent.ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, HttpClient> clients = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public HttpArchiveImageSource(ArchiveImageSourceProperties properties) {
        this.properties = properties;
        this.permitGuard = new SourcePermitGuard(
                properties.getHttpMaxConcurrency(), properties.getAcquireTimeout());
    }

    @Override
    public boolean supports(PathDO image) {
        return image != null
                && "HTTP".equalsIgnoreCase(image.getSourceType())
                && image.getSourceNode() != null
                && properties.getHttpNodes().containsKey(image.getSourceNode());
    }

    @Override
    public InputStream open(PathDO image) throws IOException {
        ArchiveImageSourceProperties.HttpNode node = requireNode(image);
        return circuits.computeIfAbsent(image.getSourceNode(), ignored -> new NetworkSourceCircuit()).open(() -> permitGuard.open(() -> {
            HttpRequest.Builder request = HttpRequest.newBuilder(resolveUri(node, image))
                    .timeout(SourceOpenBudget.limit(orDefault(node.getReadTimeout(), Duration.ofSeconds(60))))
                    .GET();
            applyAuth(node, request);
            try {
                HttpResponse<InputStream> response = client(image.getSourceNode(), node).send(
                        request.build(), TimedHttpBody.handler(orDefault(node.getReadTimeout(), Duration.ofSeconds(60))));
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    response.body().close();
                    throw new SourceHttpStatusException("HTTP", response.statusCode());
                }
                return ImageReadStream.withLength(response.body(),
                        ImageReadStream.httpLength(response.headers()));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException("HTTP 图片读取被中断", exception);
            }
        }));
    }

    @Override
    public long size(PathDO image) throws IOException {
        if (image.getFileSize() != null && image.getFileSize() >= 0) {
            return image.getFileSize();
        }
        ArchiveImageSourceProperties.HttpNode node = requireNode(image);
        return circuits.computeIfAbsent(image.getSourceNode(), ignored -> new NetworkSourceCircuit()).size(() -> permitGuard.call(() -> {
            HttpRequest.Builder request = HttpRequest.newBuilder(resolveUri(node, image))
                    .timeout(SourceOpenBudget.limit(orDefault(node.getReadTimeout(), Duration.ofSeconds(60))))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody());
            applyAuth(node, request);
            try {
                HttpResponse<Void> response = client(image.getSourceNode(), node).send(
                        request.build(), HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() == 502 || response.statusCode() == 503 || response.statusCode() == 504) {
                    throw new SourceHttpStatusException("HTTP", response.statusCode());
                }
                if (response.statusCode() < 200 || response.statusCode() >= 300) return -1L;
                return response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException("HTTP 图片大小查询被中断", exception);
            }
        }));
    }

    public java.util.Map<String, Object> runtimeSnapshot() {
        return NetworkRuntimeSnapshot.of(permitGuard, properties.getHttpNodes().keySet(), circuits);
    }

    @Override
    public String describeSource(PathDO image) {
        return "HTTP";
    }

    private ArchiveImageSourceProperties.HttpNode requireNode(PathDO image) throws IOException {
        ensureOpen();
        ArchiveImageSourceProperties.HttpNode node = properties.getHttpNodes().get(image.getSourceNode());
        if (node == null || node.getBaseUrl() == null || node.getBaseUrl().isBlank()) {
            throw new IOException("HTTP 图片节点未配置: " + image.getSourceNode());
        }
        return node;
    }

    private URI resolveUri(ArchiveImageSourceProperties.HttpNode node, PathDO image) throws IOException {
        Path relative = ArchiveImagePathSupport.relativePath(image);
        String safePath = Arrays.stream(relative.toString().replace('\\', '/').split("/"))
                .map(segment -> URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
        String base = node.getBaseUrl().trim();
        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            throw new IOException("HTTP 图片节点仅允许 http/https 协议");
        }
        if (!base.endsWith("/")) {
            base += "/";
        }
        URI baseUri = URI.create(base);
        if (baseUri.getHost() == null) {
            throw new IOException("HTTP 图片节点地址无效");
        }
        return baseUri.resolve(safePath);
    }

    private synchronized HttpClient client(String sourceNode, ArchiveImageSourceProperties.HttpNode node) throws IOException {
        ensureOpen();
        Duration connectTimeout = orDefault(node.getConnectTimeout(), Duration.ofSeconds(5));
        String key = sourceNode + "|" + node.getBaseUrl().trim() + "|" + connectTimeout.toMillis();
        return clients.computeIfAbsent(key, ignored -> HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    private void ensureOpen() throws IOException {
        if (closed) throw new IOException("HTTP 图片来源已关闭");
    }

    @PreDestroy
    public synchronized void close() {
        if (closed) return;
        closed = true;
        // Do not wait indefinitely for a consumer holding an open response body.
        clients.values().forEach(HttpClient::shutdownNow);
        clients.clear();
    }

    private void applyAuth(ArchiveImageSourceProperties.HttpNode node, HttpRequest.Builder request) {
        if (node.getAuthValue() != null && !node.getAuthValue().isBlank()) {
            String header = node.getAuthHeader() == null || node.getAuthHeader().isBlank()
                    ? "Authorization"
                    : node.getAuthHeader().trim();
            request.header(header, node.getAuthValue());
        }
    }

    private Duration orDefault(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }
}
