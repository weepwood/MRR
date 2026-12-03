package com.zjcxph.imgapi.security;

import com.zjcxph.imgapi.config.OssProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OssCredentialsProviderTest {
    @Test
    void loadedDatabaseCredentialsOverrideServerValuesForBothClients() {
        var vault = mock(OssCredentialVault.class);
        var stored = new OssCredentialVault.StoredCredential("opaque", 2);
        when(vault.loadForStartup()).thenReturn(stored);
        when(vault.decryptForStartup(stored)).thenReturn(new OssCredentialCipher.Credentials("new-id", "new-secret"));
        var props = new OssProperties(); props.setAccessKeyId("old-id"); props.setAccessKeySecret("old-secret");
        var provider = new OssCredentialsProvider(vault, props);
        assertThat(provider.credentials().id()).isEqualTo("new-id");
        assertThat(provider.credentials().secret()).isEqualTo("new-secret");
        assertThat(provider.loadedGeneration()).isEqualTo(2);
    }

    @Test
    void absentStoreUsesExistingServerCredentials() {
        var vault = mock(OssCredentialVault.class);
        var props = new OssProperties(); props.setAccessKeyId("server-id"); props.setAccessKeySecret("server-secret");
        var provider = new OssCredentialsProvider(vault, props);
        assertThat(provider.credentials().id()).isEqualTo("server-id");
        assertThat(provider.loadedGeneration()).isZero();
    }

    @Test
    void corruptStoredCredentialsNeverFallBackSilently() {
        var vault = mock(OssCredentialVault.class);
        var stored = new OssCredentialVault.StoredCredential("bad", 1);
        when(vault.loadForStartup()).thenReturn(stored);
        when(vault.decryptForStartup(stored)).thenThrow(new IllegalStateException("cannot decrypt"));
        assertThatThrownBy(() -> new OssCredentialsProvider(vault, new OssProperties()))
                .isInstanceOf(IllegalStateException.class);
    }
}
