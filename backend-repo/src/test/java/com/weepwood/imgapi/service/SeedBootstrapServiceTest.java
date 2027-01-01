package com.weepwood.imgapi.service;

import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SeedBootstrapServiceTest {
    private static final String SYNTHETIC = "abcdefghijklmno123456789ABCDEFGH";
    @TempDir Path directory;

    @Test
    void bootstrapsOnlyDisabledSeedAndRecordsSystemAudit() throws Exception {
        var mapper = mock(AuthUserMapper.class);
        var service = new SeedBootstrapService(mapper);
        var file = directory.resolve("bootstrap.txt");
        Files.writeString(file, SYNTHETIC);
        when(mapper.findByUsername("br_admin")).thenReturn(seed());
        when(mapper.bootstrapSeed(eq(42L), eq(7), anyString())).thenReturn(1);
        when(mapper.insertSecurityChangeAudit("SYSTEM_SEED_BOOTSTRAPPED", null, 42L, null, null)).thenReturn(1);
        assertThat(service.bootstrap(file)).isTrue();
        var hashed = ArgumentCaptor.forClass(String.class);
        verify(mapper).bootstrapSeed(eq(42L), eq(7), hashed.capture());
        assertThat(PasswordUtil.matches(SYNTHETIC, hashed.getValue())).isTrue();
        verify(mapper).insertSecurityChangeAudit("SYSTEM_SEED_BOOTSTRAPPED", null, 42L, null, null);
        assertThat(Files.exists(file)).isTrue();
    }

    @Test
    void acceptsWindowsPowershellUtf8Bom() throws Exception {
        var mapper = mock(AuthUserMapper.class);
        var service = new SeedBootstrapService(mapper);
        var file = directory.resolve("bootstrap-bom.txt");
        Files.writeString(file, "\ufeff" + SYNTHETIC + "\r\n");
        when(mapper.findByUsername("br_admin")).thenReturn(seed());
        when(mapper.bootstrapSeed(eq(42L), eq(7), anyString())).thenReturn(1);
        when(mapper.insertSecurityChangeAudit("SYSTEM_SEED_BOOTSTRAPPED", null, 42L, null, null)).thenReturn(1);
        assertThat(service.bootstrap(file)).isTrue();
    }

    @Test
    void alreadyChangedAccountIsNeverOverwrittenOrRequiredToHaveAFile() {
        var mapper = mock(AuthUserMapper.class);
        var service = new SeedBootstrapService(mapper);
        var account = seed();
        account.setPasswordHash("synthetic-other");
        when(mapper.findByUsername("br_admin")).thenReturn(account);
        assertThat(service.bootstrap(directory.resolve("missing"))).isFalse();
        verify(mapper, never()).bootstrapSeed(anyLong(), anyInt(), anyString());
    }

    @Test
    void missingOrInvalidFileFailsClosedWithoutUpdatingAccount() throws Exception {
        var mapper = mock(AuthUserMapper.class);
        var service = new SeedBootstrapService(mapper);
        when(mapper.findByUsername("br_admin")).thenReturn(seed());
        assertThatThrownBy(() -> service.bootstrap(directory.resolve("missing"))).isInstanceOf(IllegalStateException.class);
        var file = directory.resolve("invalid");
        Files.writeString(file, "short");
        assertThatThrownBy(() -> service.bootstrap(file)).isInstanceOf(IllegalStateException.class);
        verify(mapper, never()).bootstrapSeed(anyLong(), anyInt(), anyString());
    }

    @Test
    void failedAuditAbortsBootstrap() throws Exception {
        var mapper = mock(AuthUserMapper.class);
        var service = new SeedBootstrapService(mapper);
        var file = directory.resolve("bootstrap.txt");
        Files.writeString(file, SYNTHETIC);
        when(mapper.findByUsername("br_admin")).thenReturn(seed());
        when(mapper.bootstrapSeed(eq(42L), eq(7), anyString())).thenReturn(1);
        assertThatThrownBy(() -> service.bootstrap(file)).isInstanceOf(IllegalStateException.class);
    }

    private static AuthUser seed() {
        var user = new AuthUser();
        user.setId(42L);
        user.setUsername("br_admin");
        user.setRoleCode("ADMIN");
        user.setStatus("active");
        user.setPasswordVersion(7);
        user.setPasswordHash("!mrr-disabled-published-seed-v1!");
        return user;
    }
}
