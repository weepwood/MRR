package com.zjcxph.imgapi.security;

import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.mapper.AuthUserMapper;
import com.zjcxph.imgapi.utils.PasswordUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Base64;

/** Dedicated credential store; never returns credentials to an HTTP caller. */
@Service
public class OssCredentialVault {
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final AuthUserMapper users;
    private final LoginRateLimiter limiter;
    private final boolean enabled;
    private final OssCredentialCipher current;
    private final OssCredentialCipher previous;

    public OssCredentialVault(JdbcTemplate jdbc, MedicalAccess access, AuthUserMapper users,
                              LoginRateLimiter limiter,
                              @Value("${mrr.oss.vault.enabled:false}") boolean enabled,
                              @Value("${mrr.oss.vault.key:}") String key,
                              @Value("${mrr.oss.vault.previous-key:}") String previousKey) {
        this.jdbc = jdbc;
        this.access = access;
        this.users = users;
        this.limiter = limiter;
        this.enabled = enabled;
        this.current = enabled ? cipher(key) : null;
        this.previous = enabled && previousKey != null && !previousKey.isBlank() ? cipher(previousKey) : null;
    }

    private static OssCredentialCipher cipher(String raw) {
        try {
            byte[] key;
            try { key = Base64.getDecoder().decode(raw); }
            catch (IllegalArgumentException ignored) { key = Base64.getUrlDecoder().decode(raw); }
            if (key.length != 32) throw new IllegalArgumentException();
            boolean identical = true;
            for (byte b : key) if (b != key[0]) { identical = false; break; }
            if (identical) throw new IllegalArgumentException();
            try { return new OssCredentialCipher(key); }
            finally { java.util.Arrays.fill(key, (byte) 0); }
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new IllegalStateException("OSS 凭据主密钥未配置或无效");
        }
    }

    public boolean isEnabled() { return enabled; }

    public long latestGeneration() {
        if (!enabled) return 0;
        Long value = jdbc.queryForObject("SELECT COALESCE(MAX(generation),0) FROM app.mrr_oss_credential", Long.class);
        return value == null ? 0 : value;
    }

    @Transactional(rollbackFor = Exception.class)
    public void save(String id, String secret, String password) {
        if (!enabled) throw new BusinessException(503, "服务器尚未启用 OSS 凭据管理");
        validate(id); validate(secret);
        if (password == null || password.isBlank() || password.length() > 512)
            throw new BusinessException(400, "请输入当前管理员密码");
        var actor = access.requireCurrentWrite("system:manage");
        if (!actor.isAdmin()) throw new BusinessException(403, "仅管理员可管理 OSS 凭据");
        String attemptKey = "oss-credential-reauth:" + actor.getId();
        if (limiter.isAccountBlocked(attemptKey)) throw new BusinessException(429, "验证尝试过多，请稍后再试");
        var user = users.findById(actor.getId());
        if (user == null || !PasswordUtil.matches(password, user.getPasswordHash())) {
            limiter.recordAccountFailure(attemptKey);
            throw new BusinessException(403, "管理员密码验证失败");
        }
        String encrypted = current.encrypt(id, secret);
        int updated = jdbc.update("INSERT INTO app.mrr_oss_credential(id,ciphertext,generation,updated_by) VALUES (1,?,1,?) " +
                "ON CONFLICT(id) DO UPDATE SET ciphertext=EXCLUDED.ciphertext,generation=app.mrr_oss_credential.generation+1,updated_by=EXCLUDED.updated_by,updated_at=CURRENT_TIMESTAMP", encrypted, actor.getId());
        if (updated != 1) throw new IllegalStateException("OSS 凭据保存失败");
        int audited = jdbc.update("INSERT INTO app.mrr_oss_credential_audit(actor_user_id,event_type) VALUES (?,?)", actor.getId(), "OSS_CREDENTIAL_UPDATED");
        if (audited != 1) throw new IllegalStateException("OSS 凭据审计写入失败");
        limiter.resetAccountFailures(attemptKey);
    }

    private static void validate(String value) {
        if (value == null || value.isBlank() || value.length() > 512 || !value.equals(value.trim())
                || value.startsWith("\"") || value.endsWith("\"") || value.startsWith("'") || value.endsWith("'")
                || value.chars().anyMatch(Character::isISOControl))
            throw new BusinessException(400, "OSS 凭据格式无效");
    }

    public StoredCredential loadForStartup() {
        if (!enabled) return null;
        var rows = jdbc.query("SELECT ciphertext,generation FROM app.mrr_oss_credential WHERE id=1",
                (result, row) -> new StoredCredential(result.getString("ciphertext"), result.getLong("generation")));
        if (rows.isEmpty()) return null;
        return rows.getFirst();
    }

    public OssCredentialCipher.Credentials decryptForStartup(StoredCredential stored) {
        if (!enabled || stored == null) throw new IllegalStateException("OSS 凭据管理不可用");
        try { return current.decrypt(stored.ciphertext()); }
        catch (IllegalStateException failure) {
            if (previous == null) throw failure;
            return previous.decrypt(stored.ciphertext());
        }
    }

    public record StoredCredential(String ciphertext, long generation) {
        @Override public String toString() { return "StoredCredential[REDACTED]"; }
    }
}
