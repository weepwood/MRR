package com.weepwood.imgapi.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.config.ArchiveImageSourceProperties;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.mapper.ImageContentMapper;
import com.weepwood.imgapi.repository.SystemAvailabilityRepository;
import com.weepwood.imgapi.storage.ResolvedImageStorage;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DiagnosticHttpLifecycleTest {
    @Test void applicationDestructionTerminatesAllFourOwnedHttpClients() throws Exception {
        var clients = new ArrayList<HttpClient>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) { exchange.sendResponseHeaders(200, -1); }
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext()) {
            var readiness = new DeploymentReadinessService(mock(JdbcTemplate.class), mock(Flyway.class),
                    new ImageProperties(), new ArchiveExportProperties(), mock(ImageUrlService.class),
                    mock(OssService.class), mock(SystemSettingService.class), 0, 48, 1, 0);
            var diagnostics = new ImageSourceDiagnosticsService(mock(ScanService.class), mock(ImageUrlService.class),
                    mock(OssService.class), mock(ImageContentMapper.class), mock(ResolvedImageStorage.class));
            var browser = new NginxBrowserService(new ImageProperties(), new ArchiveImageSourceProperties(), new ObjectMapper());
            var availability = new SystemAvailabilityService(mock(SystemAvailabilityRepository.class), mock(JdbcTemplate.class),
                    TransactionOperations.withoutTransaction(), false, 120000, 3000, "", 365, "UTC");
            context.registerBean(DeploymentReadinessService.class, () -> readiness);
            context.registerBean(ImageSourceDiagnosticsService.class, () -> diagnostics);
            context.registerBean(NginxBrowserService.class, () -> browser);
            context.registerBean(SystemAvailabilityService.class, () -> availability);
            context.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
            for (Object owner : new Object[]{readiness, diagnostics, browser, availability}) {
                clients.add((HttpClient) ReflectionTestUtils.getField(owner, "httpClient"));
            }
            context.refresh();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"))
                    .timeout(Duration.ofSeconds(2)).GET().build();
            for (var client : clients) {
                assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
            }
            context.close();
            var stopped = new ArrayList<Boolean>();
            for (var client : clients) stopped.add(client.awaitTermination(Duration.ofMillis(500)));
            assertThat(stopped).containsExactly(true, true, true, true);
            assertThat(((ExecutorService) ReflectionTestUtils.getField(readiness, "ossHealthExecutor")).isShutdown()).isTrue();
        } finally {
            clients.forEach(HttpClient::shutdownNow);
            server.stop(0);
        }
    }
}
