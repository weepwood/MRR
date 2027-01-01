package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.security.OssCredentialVault;
import com.weepwood.imgapi.security.OssCredentialsProvider;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OssCredentialControllerTest {
    @Test
    void statusUsesOneStoredSnapshotForTargetAndGeneration() {
        var vault = mock(OssCredentialVault.class);
        var provider = mock(OssCredentialsProvider.class);
        when(provider.effectiveProperties()).thenReturn(new com.weepwood.imgapi.config.OssProperties());
        when(provider.loadedGeneration()).thenReturn(1L);
        when(vault.isEnabled()).thenReturn(true);
        var stored = new OssCredentialVault.StoredCredential("synthetic-envelope", 2);
        when(vault.loadForStartup()).thenReturn(stored);
        var target = com.weepwood.imgapi.security.OssStorageTarget.parse("https://oss.example.test", "synthetic", "test", true);
        when(vault.decryptForStartup(stored)).thenReturn(
                new com.weepwood.imgapi.security.OssCredentialCipher.Credentials("synthetic-id","synthetic-secret",target));
        var response = new MockHttpServletResponse();
        var status = new OssCredentialController(vault, provider).status(response).getData();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(status).containsEntry("saved", true).containsEntry("pendingRestart", true)
                .containsEntry("target",target).containsEntry("targetLocked",true);
        assertThat(status.toString()).doesNotContain("synthetic-id","synthetic-secret","synthetic-envelope");
        verify(vault).loadForStartup();
        verify(vault).decryptForStartup(stored);
        verify(vault).isEnabled();
        verifyNoMoreInteractions(vault);
    }

    @Test
    void lostStoredSnapshotCannotBeReportedAsInitialConfiguration() {
        var vault = mock(OssCredentialVault.class);
        var provider = mock(OssCredentialsProvider.class);
        when(provider.effectiveProperties()).thenReturn(new com.weepwood.imgapi.config.OssProperties());
        when(provider.loadedGeneration()).thenReturn(1L);
        var controller = new OssCredentialController(vault, provider);
        assertThatThrownBy(() -> controller.status(new MockHttpServletResponse()))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("版本");
    }

    @Test
    void refusesPlainRemoteAndUntrustedForwardedHttps() {
        var vault = mock(OssCredentialVault.class);
        var controller = new OssCredentialController(vault, mock(OssCredentialsProvider.class));
        var req = new MockHttpServletRequest(); req.setRemoteAddr("192.0.2.3");
        req.addHeader("X-Forwarded-Proto", "https");
        var body = new OssCredentialController.WriteRequest();
        body.setAccessKeyId("synthetic-id"); body.setAccessKeySecret("synthetic-secret"); body.setCurrentPassword("synthetic-password");
        assertThatThrownBy(() -> controller.update(body, req, new MockHttpServletResponse())).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(vault);
    }

    @Test
    void acceptsTrustedHttpsProxyAndDoesNotReturnSecret() {
        var vault = mock(OssCredentialVault.class);
        var controller = new OssCredentialController(vault, mock(OssCredentialsProvider.class));
        var req = new MockHttpServletRequest(); req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-Proto", "https"); req.addHeader("X-Forwarded-For", "192.0.2.10");
        var body = new OssCredentialController.WriteRequest();
        body.setAccessKeyId("synthetic-id"); body.setAccessKeySecret("synthetic-secret"); body.setCurrentPassword("synthetic-password");
        var response = new MockHttpServletResponse();
        var result = controller.update(body, req, response);
        verify(vault).save("synthetic-id", "synthetic-secret", "synthetic-password");
        assertThat(result.toString()).doesNotContain("synthetic-id", "synthetic-secret", "synthetic-password");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(body.toString()).doesNotContain("synthetic-id", "synthetic-secret", "synthetic-password");
    }

    @Test
    void localProxyOverHttpDoesNotCountAsLocalBrowser() {
        var req = new MockHttpServletRequest(); req.setRemoteAddr("127.0.0.1"); req.setServerName("localhost");
        req.addHeader("X-Forwarded-Proto", "http"); req.addHeader("X-Forwarded-For", "192.0.2.10");
        assertThat(OssCredentialController.safeTransport(req)).isFalse();
    }
}
