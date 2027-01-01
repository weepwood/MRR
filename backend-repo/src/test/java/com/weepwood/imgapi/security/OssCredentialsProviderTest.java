package com.weepwood.imgapi.security;

import com.weepwood.imgapi.config.OssProperties;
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
    @Test
    void firstBoundTargetSharedWithoutMutatingOriginalServerProperties() {
        var vault = mock(OssCredentialVault.class);
        var stored = new OssCredentialVault.StoredCredential("opaque", 2);
        var target = OssStorageTarget.parse("oss.example.test", "mrr-demo", "cn-hangzhou");
        when(vault.loadForStartup()).thenReturn(stored);
        when(vault.decryptForStartup(stored)).thenReturn(new OssCredentialCipher.Credentials("id", "secret", target));
        var props = new OssProperties();
        var provider = new OssCredentialsProvider(vault, props);
        assertThat(provider.effectiveProperties().getEndpoint()).isEqualTo(target.endpoint());
        assertThat(provider.effectiveProperties().getBucket()).isEqualTo(target.bucket());
        assertThat(provider.effectiveProperties().getRegion()).isEqualTo(target.region());
        assertThat(props.getEndpoint()).isNull();
        props.setEndpoint("other.example.test");
        assertThatThrownBy(() -> new OssCredentialsProvider(vault, props)).isInstanceOf(IllegalStateException.class);
    }
}
