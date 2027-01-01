package com.weepwood.imgapi.storage;

import com.sun.net.httpserver.HttpServer;
import com.weepwood.imgapi.config.ArchiveImageSourceProperties;
import com.weepwood.imgapi.entity.PathDO;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class HttpArchiveImageSourceTest {

    @Test
    void springDestructionTerminatesOwnedClientsAndRejectsFurtherReads() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                exchange.sendResponseHeaders(200, 1);
                exchange.getResponseBody().write(7);
            }
        });
        server.start();
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        java.net.http.HttpClient owned = null;
        try {
            var properties = new ArchiveImageSourceProperties();
            var node = new ArchiveImageSourceProperties.HttpNode();
            node.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.setHttpNodes(Map.of("node", node));
            context.registerBean(HttpArchiveImageSource.class, () -> new HttpArchiveImageSource(properties));
            context.refresh();
            var source = context.getBean(HttpArchiveImageSource.class);
            var image = new PathDO();
            image.setSourceType("HTTP"); image.setSourceNode("node"); image.setSourceRef("synthetic.png");
            try (var input = source.open(image)) { assertThat(input.readAllBytes()).containsExactly((byte)7); }
            var clients = (Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(source, "clients");
            assertThat(clients).hasSize(1);
            owned = (java.net.http.HttpClient) clients.values().iterator().next();
            try (var input = source.open(image)) { assertThat(input.readAllBytes()).containsExactly((byte)7); }
            assertThat(clients.values().iterator().next()).isSameAs(owned);
            context.close();
            assertThat(owned.awaitTermination(java.time.Duration.ofSeconds(2))).isTrue();
            assertThat(clients).isEmpty();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.open(image)).isInstanceOf(java.io.IOException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.size(image)).isInstanceOf(java.io.IOException.class);
            source.close();
            assertThat(requests.get()).isEqualTo(2);
            assertThat(clients).isEmpty();
        } finally {
            context.close();
            if (owned != null) owned.shutdownNow();
            server.stop(0);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {200, 204, 206})
    void partialOrNoContentCannotSupplyAFullImageOrItsSize(int status) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/part", exchange -> {
            try (exchange) {
                if (status != 204) {
                    exchange.getResponseHeaders().set("Content-Range", "bytes 0-1/20");
                    exchange.getResponseHeaders().set("Content-Length", "2");
                }
                boolean body = status != 204 && "GET".equals(exchange.getRequestMethod());
                exchange.sendResponseHeaders(status, body ? 2 : -1);
                if (body) exchange.getResponseBody().write(new byte[]{1, 2});
            }
        });
        server.createContext("/full", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Length", "3");
                boolean body = "GET".equals(exchange.getRequestMethod());
                exchange.sendResponseHeaders(200, body ? 3 : -1);
                if (body) exchange.getResponseBody().write(new byte[]{1, 2, 3});
            }
        });
        server.start();
        var properties = new ArchiveImageSourceProperties();
        properties.setHttpMaxConcurrency(1);
        properties.setAcquireTimeout(java.time.Duration.ofMillis(250));
        var node = new ArchiveImageSourceProperties.HttpNode();
        node.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setHttpNodes(Map.of("synthetic", node));
        var source = new HttpArchiveImageSource(properties);
        var image = new PathDO();
        image.setSourceNode("synthetic");
        image.setSourceType("HTTP");
        image.setSourceRef("part");
        try {
            org.junit.jupiter.api.Assertions.assertAll(
                    () -> assertThat(source.size(image)).isEqualTo(-1L),
                    () -> org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
                        try (var stream = source.open(image)) { stream.readAllBytes(); }
                    }).isInstanceOf(java.io.IOException.class));
            image.setSourceRef("full");
            assertThat(source.size(image)).isEqualTo(3L);
            try (var stream = source.open(image)) {
                assertThat(stream.readAllBytes()).containsExactly(1, 2, 3);
            }
        } finally {
            source.close();
            server.stop(0);
        }
    }

    @Test
    void stalledBodyTimesOutAndNextRequestCanUseReleasedPermit() throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        var headerSent = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/slow", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write(1);
                exchange.getResponseBody().flush();
                headerSent.countDown();
                try { release.await(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        });
        server.createContext("/fast", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 1);
                exchange.getResponseBody().write(7);
            }
        });
        server.start();
        try {
            var properties = new ArchiveImageSourceProperties();
            properties.setHttpMaxConcurrency(1);
            properties.setAcquireTimeout(java.time.Duration.ofMillis(200));
            var node = new ArchiveImageSourceProperties.HttpNode();
            node.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            node.setReadTimeout(java.time.Duration.ofSeconds(1));
            properties.setHttpNodes(Map.of("node", node));
            var source = new HttpArchiveImageSource(properties);
            PathDO slow = new PathDO();
            slow.setSourceType("HTTP"); slow.setSourceNode("node"); slow.setSourceRef("slow");
            var fast = new PathDO();
            fast.setSourceType("HTTP"); fast.setSourceNode("node"); fast.setSourceRef("fast");
            try (var input = source.open(slow)) {
                assertThat(headerSent.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(input.read()).isEqualTo(1);
                var pending = executor.submit(() -> {
                    try { input.read(); return false; }
                    catch (java.net.SocketTimeoutException expected) { return true; }
                });
                assertThat(pending.get(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            } finally { release.countDown(); }
            try (var input = source.open(fast)) { assertThat(input.readAllBytes()).containsExactly((byte)7); }
        } finally {
            release.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void circuitRejectsFailedNodeWithoutBlockingHealthyNode() throws Exception {
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/bad", exchange -> {
            requests.incrementAndGet();
            try (exchange) { exchange.sendResponseHeaders(503, -1); }
        });
        server.createContext("/ok", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 1);
                exchange.getResponseBody().write(7);
            }
        });
        server.start();
        try {
            var properties = new ArchiveImageSourceProperties();
            var bad = new ArchiveImageSourceProperties.HttpNode();
            var good = new ArchiveImageSourceProperties.HttpNode();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            bad.setBaseUrl(base + "/bad/");
            good.setBaseUrl(base + "/ok/");
            // 节点名避免使用纯十六进制字符，防止与随机 circuitId(UUID) 子串撞车导致偶发失败。
            properties.setHttpNodes(Map.of("broken-node", bad, "healthy-node", good));
            var source = new HttpArchiveImageSource(properties);
            var image = new PathDO();
            image.setSourceType("HTTP"); image.setSourceNode("broken-node"); image.setSourceRef("synthetic.png");
            for (int i = 0; i < 3; i++) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.open(image))
                        .isInstanceOf(SourceHttpStatusException.class);
            }
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> source.open(image))
                    .isInstanceOf(SourceNodeCircuit.CircuitOpen.class);
            assertThat(requests.get()).isEqualTo(3);
            assertThat(source.runtimeSnapshot().toString()).contains("state=OPEN", "state=UNOBSERVED")
                    .doesNotContain("broken-node", "healthy-node", "127.0.0.1");
            image.setSourceNode("healthy-node");
            try (var input = source.open(image)) { assertThat(input.readAllBytes()).containsExactly((byte)7); }
        } finally { server.stop(0); }
    }

    @Test
    void requestsHighBahBySjhDirectory() throws Exception {
        AtomicReference<String> requestedPath = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestedPath.set(exchange.getRequestURI().getPath());
            byte[] body = "http-image".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            ArchiveImageSourceProperties properties = new ArchiveImageSourceProperties();
            ArchiveImageSourceProperties.HttpNode node = new ArchiveImageSourceProperties.HttpNode();
            node.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/images/");
            properties.setHttpNodes(Map.of("archive-http", node));
            HttpArchiveImageSource source = new HttpArchiveImageSource(properties);
            PathDO image = new PathDO(
                    13,
                    "24.04.07",
                    "0013.jpg",
                    "666666",
                    "10000000",
                    "00789124",
                    "HTTP",
                    "archive-http",
                    null,
                    null,
                    null);

            try (var input = source.open(image)) {
                assertThat(input.readAllBytes()).isEqualTo("http-image".getBytes(StandardCharsets.UTF_8));
            }
            assertThat(requestedPath.get()).isEqualTo(
                    "/images/24.04/24.04.07/00789124-10000000/0013.jpg");
        } finally {
            server.stop(0);
        }
    }
}
