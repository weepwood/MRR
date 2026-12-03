package com.zjcxph.imgapi.security;

import com.zjcxph.imgapi.config.OssProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Component;

/** One immutable startup snapshot shared by all OSS clients. */
@Component
@DependsOnDatabaseInitialization
public class OssCredentialsProvider {
    private final OssCredentialCipher.Credentials credentials;
    private final long loadedGeneration;

    public OssCredentialsProvider(OssCredentialVault vault, OssProperties properties) {
        var stored = vault.loadForStartup();
        if (stored == null) {
            credentials = new OssCredentialCipher.Credentials(properties.getAccessKeyId(), properties.getAccessKeySecret());
            loadedGeneration = 0;
        } else {
            credentials = vault.decryptForStartup(stored);
            loadedGeneration = stored.generation();
        }
    }

    public OssCredentialCipher.Credentials credentials() { return credentials; }
    public long loadedGeneration() { return loadedGeneration; }
}
