package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.OssCredentialVault;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.security.LoginRateLimiter;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({OssCredentialVault.class, MedicalAccess.class, OssCredentialVaultPostgresqlIT.TestConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "mrr.oss.vault.enabled=true",
        "mrr.oss.vault.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "JWT_SECRET_KEY=synthetic-please-use-random-material-in-production-123456789"
})
class OssCredentialVaultPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @TestConfiguration
    static class TestConfig {
        @Bean LoginRateLimiter rateLimiter() { return org.mockito.Mockito.mock(LoginRateLimiter.class); }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired OssCredentialVault vault;
    private long actorId;
    private java.util.Map<String, Object> original;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM app.mrr_oss_credential_audit");
        jdbc.update("DELETE FROM app.mrr_oss_credential");
        original = jdbc.queryForMap("SELECT id,password_hash,must_change_password,status FROM app.mr_auth_user WHERE username='br_admin'");
        actorId = ((Number) original.get("id")).longValue();
        jdbc.update("UPDATE app.mr_auth_user SET password_hash=?,must_change_password=false,status='active' WHERE id=?",
                PasswordUtil.encode("synthetic-password"), actorId);
        var session = new AuthSession(); session.setId(actorId); session.setUsername("br_admin"); session.setRoleCode("ADMIN");
        AuthContext.setCurrentUser(session);
    }

    @AfterEach
    void clean() {
        AuthContext.clear();
        jdbc.execute("ALTER TABLE app.mrr_oss_credential_audit DROP CONSTRAINT IF EXISTS synthetic_reject_oss_audit");
        jdbc.update("DELETE FROM app.mrr_oss_credential_audit");
        jdbc.update("DELETE FROM app.mrr_oss_credential");
        jdbc.update("UPDATE app.mr_auth_user SET password_hash=?,must_change_password=?,status=? WHERE id=?",
                original.get("password_hash"), original.get("must_change_password"), original.get("status"), actorId);
    }

    @Test
    void realDatabaseStoresAuthenticatedCiphertextAndAuditsActor() {
        vault.save("synthetic-oss-id", "synthetic-oss-secret", "synthetic-password");
        String encrypted = jdbc.queryForObject("SELECT ciphertext FROM app.mrr_oss_credential WHERE id=1", String.class);
        assertThat(encrypted).doesNotContain("synthetic-oss-id", "synthetic-oss-secret", "synthetic-password");
        var decrypted = vault.decryptForStartup(vault.loadForStartup());
        assertThat(decrypted.id()).isEqualTo("synthetic-oss-id");
        assertThat(decrypted.secret()).isEqualTo("synthetic-oss-secret");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_oss_credential_audit WHERE actor_user_id=? AND event_type='OSS_CREDENTIAL_UPDATED'", Integer.class, actorId)).isEqualTo(1);
    }

    @Test
    void failedAuditRollsBackCiphertextAndGeneration() {
        vault.save("old-synthetic-id", "old-synthetic-secret", "synthetic-password");
        jdbc.execute("ALTER TABLE app.mrr_oss_credential_audit ADD CONSTRAINT synthetic_reject_oss_audit CHECK (event_type <> 'OSS_CREDENTIAL_UPDATED') NOT VALID");
        assertThatThrownBy(() -> vault.save("new-synthetic-id", "new-synthetic-secret", "synthetic-password"))
                .isInstanceOf(RuntimeException.class);
        var stored = vault.loadForStartup();
        assertThat(stored.generation()).isEqualTo(1);
        assertThat(vault.decryptForStartup(stored).id()).isEqualTo("old-synthetic-id");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_oss_credential_audit", Integer.class)).isEqualTo(1);
    }
}
