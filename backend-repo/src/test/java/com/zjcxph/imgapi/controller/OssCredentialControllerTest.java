package com.zjcxph.imgapi.controller;

import com.zjcxph.imgapi.security.OssCredentialVault;
import com.zjcxph.imgapi.security.OssCredentialsProvider;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OssCredentialControllerTest {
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
