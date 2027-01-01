package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.OssCredentialsProvider;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import com.weepwood.imgapi.utils.PasswordUtil;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

// Shut down the real scheduler before the next class reuses this fork's database.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "management.server.port=-1",
        "aes.secret.key=synthetic-test-key-32-characters",
        "mrr.oss.vault.enabled=true",
        "mrr.oss.vault.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
})
class OssCredentialApplicationPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @LocalServerPort int port;
    @Autowired OssCredentialsProvider provider;
    @Autowired JdbcTemplate jdbc;
    @Autowired DeploymentReadinessService readiness;

    @Test
    void startsAfterMigrationAndDeniesAnonymousCredentialAccess() throws Exception {
        assertThat(provider.loadedGeneration()).isZero();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/system/oss-credentials"))
                .GET().build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void administratorCanSaveOnlyAfterReauthenticationAndCannotReadSecretsBack() throws Exception {
        var original = jdbc.queryForMap("SELECT id,password_hash,must_change_password,status FROM app.mr_auth_user WHERE username='br_admin'");
        long id = ((Number) original.get("id")).longValue();
        var client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;
        try {
            jdbc.update("UPDATE app.mr_auth_user SET password_hash=?,must_change_password=false,status='active' WHERE id=?", PasswordUtil.encode("synthetic-password"), id);
            var login = HttpRequest.newBuilder(URI.create(base + "/api/v1/auth/login")).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"br_admin\",\"password\":\"synthetic-password\"}")).build();
            var loginResponse = client.send(login, HttpResponse.BodyHandlers.ofString());
            var match = java.util.regex.Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"").matcher(loginResponse.body());
            assertThat(match.find()).isTrue();
            String token = match.group(1);
            String path = base + "/api/v1/system/oss-credentials";
            var wrong = HttpRequest.newBuilder(URI.create(path)).header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"accessKeyId\":\"synthetic-id\",\"accessKeySecret\":\"synthetic-secret\",\"currentPassword\":\"wrong\"}")).build();
            // Isolated test has no real storage. Its readiness snapshot starts read-only;
            // verify that protection first, then simulate a healthy snapshot for this flow.
            ReflectionTestUtils.setField(readiness, "cachedSnapshot", java.util.Map.of("readOnly", true));
            assertThat(client.send(wrong, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(503);
            ReflectionTestUtils.setField(readiness, "cachedSnapshot", java.util.Map.of("readOnly", false));
            assertThat(client.send(wrong, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_oss_credential", Integer.class)).isZero();
            var correct = HttpRequest.newBuilder(URI.create(path)).header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"accessKeyId\":\"synthetic-id\",\"accessKeySecret\":\"synthetic-secret\",\"currentPassword\":\"synthetic-password\"}")).build();
            assertThat(client.send(correct, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            var status = HttpRequest.newBuilder(URI.create(path)).header("Authorization", "Bearer " + token).GET().build();
            var result = client.send(status, HttpResponse.BodyHandlers.ofString());
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.body()).contains("pendingRestart").doesNotContain("synthetic-id", "synthetic-secret", "synthetic-password");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_oss_credential_audit WHERE actor_user_id=?", Integer.class, id)).isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM app.mrr_oss_credential_audit WHERE actor_user_id=?", id);
            jdbc.update("DELETE FROM app.mrr_oss_credential WHERE updated_by=?", id);
            jdbc.update("UPDATE app.mr_auth_user SET password_hash=?,must_change_password=?,status=? WHERE id=?", original.get("password_hash"), original.get("must_change_password"), original.get("status"), id);
        }
    }
}
