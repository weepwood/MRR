package com.weepwood.imgapi.security;

import com.weepwood.imgapi.config.OssProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Component;

/** One immutable startup snapshot shared by all OSS clients. */
@Component
@DependsOnDatabaseInitialization
public class OssCredentialsProvider {
    private final OssCredentialCipher.Credentials credentials;
    private final long loadedGeneration;
    private final OssProperties effectiveProperties;

    public OssCredentialsProvider(OssCredentialVault vault, OssProperties properties) {
        effectiveProperties = new OssProperties();
        org.springframework.beans.BeanUtils.copyProperties(properties, effectiveProperties);
        var stored = vault.loadForStartup();
        if (stored == null) {
            credentials = new OssCredentialCipher.Credentials(properties.getAccessKeyId(), properties.getAccessKeySecret());
            loadedGeneration = 0;
        } else {
            credentials = vault.decryptForStartup(stored);
            loadedGeneration = stored.generation();
            if (credentials.target() != null) {
                var target = credentials.target();
                if (OssStorageTarget.anyConfigured(properties) && !target.compatibleWith(OssStorageTarget.from(properties)))
                    throw new IllegalStateException("OSS 已保存目标与服务器配置不一致");
                effectiveProperties.setEndpoint(target.endpoint());
                effectiveProperties.setBucket(target.bucket());
                effectiveProperties.setRegion(target.region());
                if(target.pathStyleAccess()!=null)effectiveProperties.setPathStyleAccess(target.pathStyleAccess());
            }
        }
    }

    public OssCredentialCipher.Credentials credentials() { return credentials; }
    public OssProperties effectiveProperties() { return effectiveProperties; }
    public long loadedGeneration() { return loadedGeneration; }
}
