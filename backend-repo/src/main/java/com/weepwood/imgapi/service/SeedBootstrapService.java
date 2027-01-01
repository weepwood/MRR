package com.weepwood.imgapi.service;

import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.PublishedSeedCredentials;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

@Service
public class SeedBootstrapService {
    private final AuthUserMapper users;

    public SeedBootstrapService(AuthUserMapper users) { this.users = users; }

    @Transactional(rollbackFor = Exception.class)
    public boolean bootstrap(Path file) {
        var account = users.findByUsername("br_admin");
        if (account == null || !PublishedSeedCredentials.DISABLED_MARKER.equals(account.getPasswordHash())
                || !"active".equals(account.getStatus()) || !"ADMIN".equalsIgnoreCase(account.getRoleCode())) {
            return false;
        }
        String secret;
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 128) {
                throw new IOException("invalid credential file");
            }
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(129);
                if (bytes.length > 128) throw new IOException("invalid credential file");
                String decoded = new String(bytes, StandardCharsets.UTF_8);
                if (decoded.startsWith("\ufeff")) decoded = decoded.substring(1);
                secret = decoded.trim();
            }
        } catch (IOException | SecurityException e) {
            throw new IllegalStateException("初始管理员凭据文件不可用，请检查安全安装步骤");
        }
        if (!secret.matches("[A-Za-z0-9_-]{32}")) {
            throw new IllegalStateException("初始管理员凭据文件格式无效，请检查安全安装步骤");
        }
        if (users.bootstrapSeed(account.getId(), account.effectivePasswordVersion(), PasswordUtil.encode(secret)) != 1) {
            return false;
        }
        if (users.insertSecurityChangeAudit("SYSTEM_SEED_BOOTSTRAPPED", null, account.getId(), null, null) != 1) {
            throw new IllegalStateException("初始管理员安全审计写入失败");
        }
        return true;
    }
}
