package com.weepwood.imgapi.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OssCredentialCipherTest {
    private final byte[] key = new byte[32];

    @Test
    void authenticatedEncryptionRoundTripsWithoutStoringEitherCredential() {
        new SecureRandom().nextBytes(key);
        var cipher = new OssCredentialCipher(key);
        var first = cipher.encrypt("synthetic-access-id", "synthetic-secret-value");
        var second = cipher.encrypt("synthetic-access-id", "synthetic-secret-value");
        assertThat(first).isNotEqualTo(second);
        assertThat(new String(Base64.getDecoder().decode(first), StandardCharsets.ISO_8859_1))
                .doesNotContain("synthetic-access-id", "synthetic-secret-value");
        var opened = cipher.decrypt(first);
        assertThat(opened.id()).isEqualTo("synthetic-access-id");
        assertThat(opened.secret()).isEqualTo("synthetic-secret-value");
        assertThat(opened.toString()).doesNotContain("synthetic-access-id", "synthetic-secret-value");
    }

    @Test
    void alteredCiphertextAndWrongKeyFailClosed() {
        new SecureRandom().nextBytes(key);
        var cipher = new OssCredentialCipher(key);
        byte[] encrypted = Base64.getDecoder().decode(cipher.encrypt("test-id", "test-secret"));
        encrypted[encrypted.length - 1] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(Base64.getEncoder().encodeToString(encrypted)))
                .isInstanceOf(IllegalStateException.class);
        byte[] other = new byte[32];
        new SecureRandom().nextBytes(other);
        assertThatThrownBy(() -> new OssCredentialCipher(other).decrypt(cipher.encrypt("test-id", "test-secret")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsMissingOrWrongLengthMasterKey() {
        assertThatThrownBy(() -> new OssCredentialCipher(new byte[31])).isInstanceOf(IllegalArgumentException.class);
    }
    @Test
    void authenticatedTargetRoundTripsAndLegacyFramesStillRead() {
        var cipher = new OssCredentialCipher(key);
        var target = OssStorageTarget.parse("oss.example.test", "mrr-demo", "cn-hangzhou");
        var value = cipher.encrypt("id", "secret", target);
        assertThat(cipher.decrypt(value).target()).isEqualTo(target);
        assertThat(cipher.decrypt(cipher.encrypt("id", "secret")).target()).isNull();
        assertThatThrownBy(() -> OssStorageTarget.parse("https://user@oss.example.test", "mrr-demo", "cn-hangzhou"))
                .isInstanceOf(IllegalArgumentException.class);
        var intranet=OssStorageTarget.parse("http://192.0.2.10:9000","mrr-demo","us-east-1",true);
        assertThat(cipher.decrypt(cipher.encrypt("id","secret",intranet)).target()).isEqualTo(intranet);
        assertThat(cipher.decrypt(value).target().pathStyleAccess()).isNull();
        assertThat(OssStorageTarget.normalizeEndpoint("HTTPS://OSS.EXAMPLE.TEST:443/")).isEqualTo("https://oss.example.test");
        assertThat(OssStorageTarget.normalizeEndpoint("http://[2001:db8::1]:9000")).isEqualTo("http://[2001:db8::1]:9000");
        for(String invalid:java.util.List.of("ftp://oss.example.test","https://oss.example.test/medical","https://oss.example.test?q=1","https://oss.example.test:0","https://oss.example.test:65536"))
            assertThatThrownBy(()->OssStorageTarget.normalizeEndpoint(invalid)).isInstanceOf(IllegalArgumentException.class);
    }
}
