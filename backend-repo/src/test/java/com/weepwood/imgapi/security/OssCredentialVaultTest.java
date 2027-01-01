package com.weepwood.imgapi.security;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OssCredentialVaultTest {
    // Only the immutable fixture is shared. Each test still verifies a fresh user with the real encoder.
    private static final String FIXTURE_PASSWORD_HASH = PasswordUtil.encode("synthetic-password");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final AuthUserMapper users = mock(AuthUserMapper.class);
    private final LoginRateLimiter limiter = mock(LoginRateLimiter.class);
    private final String key = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    private OssCredentialVault vault;

    @BeforeEach
    void setup() {
        vault = new OssCredentialVault(jdbc, access, users, limiter, true, key, "");
        AuthSession actor = new AuthSession(); actor.setId(5L); actor.setUsername("synthetic-operator"); actor.setRoleCode("ADMIN");
        when(access.requireCurrentWrite("system:manage")).thenReturn(actor);
        AuthUser user = new AuthUser(); user.setPasswordHash(FIXTURE_PASSWORD_HASH);
        when(users.findById(5L)).thenReturn(user);
    }

    @Test
    void passwordMismatchMustNotPersistCredentialsOrAudit() {
        assertThatThrownBy(() -> vault.save("synthetic-id", "synthetic-secret", "incorrect"))
                .isInstanceOf(RuntimeException.class);
        verifyNoInteractions(jdbc);
        verify(limiter).recordAccountFailure(anyString());
    }

    @Test
    void correctPasswordWritesOnlyCiphertextAndAudit() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        vault.save("synthetic-id", "synthetic-secret", "synthetic-password");
        var sqlArgs = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(2)).update(anyString(), sqlArgs.capture());
        String written = java.util.Arrays.deepToString(sqlArgs.getAllValues().toArray());
        assertThat(written).doesNotContain("synthetic-id", "synthetic-secret", "synthetic-password");
    }

    @Test
    void disabledVaultRejectsWritesWithoutCheckingCredentials() {
        var disabled = new OssCredentialVault(jdbc, access, users, limiter, false, "", "");
        assertThatThrownBy(() -> disabled.save("id", "secret", "password")).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(jdbc, access, users);
    }

    @Test
    void lockedReauthenticationIsRejected() {
        when(limiter.isAccountBlocked(anyString())).thenReturn(true);
        assertThatThrownBy(() -> vault.save("synthetic-id", "synthetic-secret", "synthetic-password"))
                .isInstanceOf(RuntimeException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void nonAdministratorCannotWriteEvenWithSystemManagePermission() {
        AuthSession actor = new AuthSession(); actor.setId(7L); actor.setRoleCode("OPERATOR");
        when(access.requireCurrentWrite("system:manage")).thenReturn(actor);
        assertThatThrownBy(() -> vault.save("synthetic-id", "synthetic-secret", "synthetic-password"))
                .isInstanceOf(RuntimeException.class);
        verifyNoInteractions(jdbc, users);
    }

    @Test
    void keyRotationReadsPreviousKeyAndEncryptsNewCredentialsWithCurrentKey() {
        byte[] oldKey = new byte[32]; java.util.Arrays.fill(oldKey, (byte) 0xfb); oldKey[0] = 7;
        String oldEncoded = Base64.getUrlEncoder().withoutPadding().encodeToString(oldKey);
        var encrypted = new OssCredentialCipher(oldKey).encrypt("old-id", "old-secret");
        var rotating = new OssCredentialVault(jdbc, access, users, limiter, true, key, oldEncoded);
        assertThat(rotating.decryptForStartup(new OssCredentialVault.StoredCredential(encrypted, 1)).id()).isEqualTo("old-id");
        var withoutPrevious = new OssCredentialVault(jdbc, access, users, limiter, true, key, "");
        assertThatThrownBy(() -> withoutPrevious.decryptForStartup(new OssCredentialVault.StoredCredential(encrypted, 1)))
                .isInstanceOf(IllegalStateException.class);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        rotating.save("new-id", "new-secret", "synthetic-password");
        var sqlArgs = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(2)).update(anyString(), sqlArgs.capture());
        String newCiphertext = (String) sqlArgs.getAllValues().getFirst()[0];
        assertThat(withoutPrevious.decryptForStartup(new OssCredentialVault.StoredCredential(newCiphertext, 2)).id()).isEqualTo("new-id");
    }
    @Test
    void targetBindingRequiresAllowedEndpointAndNoExistingReferences() {
        var target = OssStorageTarget.parse("oss.example.test", "mrr-demo", "cn-hangzhou",true);
        var props = new com.weepwood.imgapi.config.OssProperties();
        assertThatThrownBy(() -> vault.save("id", "secret", "synthetic-password", target, props))
                .isInstanceOf(RuntimeException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        org.springframework.test.util.ReflectionTestUtils.setField(vault, "allowedEndpoints", "oss.example.test");
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        assertThatThrownBy(() -> vault.save("id", "secret", "synthetic-password", target, props))
                .isInstanceOf(RuntimeException.class);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        vault.save("id", "secret", "synthetic-password", target, props);
        var args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(2)).update(anyString(), args.capture());
        assertThat(vault.decryptForStartup(new OssCredentialVault.StoredCredential(
                (String) args.getAllValues().getFirst()[0], 1)).target()).isEqualTo(target);
    }
    @Test
    void privateEndpointAllowlistIncludesSchemeAndPortExactly(){
        var props=new com.weepwood.imgapi.config.OssProperties();
        org.springframework.test.util.ReflectionTestUtils.setField(vault,"allowedEndpoints","http://192.0.2.10:9000");
        for(String wrong:java.util.List.of("https://192.0.2.10:9000","http://192.0.2.10:9001","http://192.0.2.11:9000"))
            assertThatThrownBy(()->vault.save("id","secret","synthetic-password",OssStorageTarget.parse(wrong,"mrr-demo","us-east-1",true),props)).isInstanceOf(RuntimeException.class);
        verify(jdbc,never()).update(anyString(),any(Object[].class));
        when(jdbc.queryForObject(anyString(),eq(Boolean.class))).thenReturn(false);
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        vault.save("id","secret","synthetic-password",OssStorageTarget.parse("http://192.0.2.10:9000","mrr-demo","us-east-1",true),props);
        verify(jdbc,times(2)).update(anyString(),any(Object[].class));
    }
    @Test
    void virtualHostRequiresSeparateExactAuthorityAndRejectsIp(){
        var props=new com.weepwood.imgapi.config.OssProperties();
        var target=OssStorageTarget.parse("https://oss.example.test:9443","mrr-demo","us-east-1",false);
        org.springframework.test.util.ReflectionTestUtils.setField(vault,"allowedEndpoints","https://oss.example.test:9443");
        assertThatThrownBy(()->vault.save("id","secret","synthetic-password",target,props)).isInstanceOf(RuntimeException.class);
        verify(jdbc,never()).update(anyString(),any(Object[].class));
        org.springframework.test.util.ReflectionTestUtils.setField(vault,"allowedEndpoints","https://oss.example.test:9443,https://mrr-demo.oss.example.test:9443");
        when(jdbc.queryForObject(anyString(),eq(Boolean.class))).thenReturn(false);
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        vault.save("id","secret","synthetic-password",target,props);
        verify(jdbc,times(2)).update(anyString(),any(Object[].class));
    }
}
