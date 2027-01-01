package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.BackendRestartGate;
import com.weepwood.imgapi.security.LoginRateLimiter;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.PasswordUtil;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BackendRestartService {
    private final String bootId = UUID.randomUUID().toString();
    private final BackendRestartGate gate;
    private final DatabaseCheckService checks;
    private final BackendRestartLauncher launcher;
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final AuthUserMapper users;
    private final LoginRateLimiter limiter;
    private final TransactionTemplate transaction;

    public BackendRestartService(BackendRestartGate gate, BackendRestartLauncher launcher, JdbcTemplate jdbc,
            MedicalAccess access, AuthUserMapper users, LoginRateLimiter limiter, PlatformTransactionManager manager,
            DatabaseCheckService checks) {
        this.checks = checks;
        this.gate = gate; this.launcher = launcher; this.jdbc = jdbc; this.access = access;
        this.users = users; this.limiter = limiter;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setTimeout(10);
    }
    public Map<String, Object> status() {
        return Map.of("available", launcher.available(), "bootId", bootId, "restarting", gate.isRestarting(),
                "databaseCheck", checks.drainState());
    }
    public Map<String, Object> request(String password) {
        if (!launcher.available()) throw new BusinessException(503, "服务器未启用网页重启");
        if (password == null || password.isBlank() || password.length() > 512)
            throw new BusinessException(400, "请输入当前管理员密码");
        // Authorization is verified again in the durable write transaction.
        boolean[] acquired = {false};
        try {
            transaction.executeWithoutResult(tx -> {
                var actor = access.requireCurrentWrite("system:manage");
                if (!actor.isAdmin()) throw new BusinessException(403, "仅管理员可重启后端");
                String key = "backend-restart-reauth:" + actor.getId();
                if (limiter.isAccountBlocked(key)) throw new BusinessException(429, "验证尝试过多，请稍后再试");
                var user = users.findById(actor.getId());
                if (user == null || !PasswordUtil.matches(password, user.getPasswordHash())) {
                    limiter.recordAccountFailure(key);
                    throw new BusinessException(403, "管理员密码验证失败");
                }
                limiter.resetAccountFailures(key);
                if (!launcher.provisioned()) throw new BusinessException(503, "运维重启任务不可用");
                if (!gate.begin()) throw new BusinessException(409, "有写请求正在执行或已申请重启，请稍后核对");
                acquired[0] = true;
                // Once the request gate is closed, no further Start POST can be admitted.
                if (!"IDLE".equals(checks.drainState())) {
                    throw new BusinessException(409, "一键检查尚未确认结束，请等待或取消后重新核对");
                }
                Boolean busy = jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM pg_catalog.pg_locks
                        WHERE locktype='advisory' AND database=(SELECT oid FROM pg_database WHERE datname=current_database())
                        AND classid=1297240657 AND objid=1 AND objsubid=2 AND granted)
                        OR EXISTS(SELECT 1 FROM app.migration_job WHERE status IN ('pending','running','cancelling'))
                        OR EXISTS(SELECT 1 FROM app.mr_scan WHERE migration_status='migrating')
                        OR EXISTS(SELECT 1 FROM app.archive_export_job WHERE status IN ('PENDING','PROCESSING'))
                        OR EXISTS(SELECT 1 FROM app.mr_smart_classification_job WHERE status IN ('PENDING','RUNNING','CANCEL_REQUESTED'))
                        OR EXISTS(SELECT 1 FROM app.mr_ocr_batch WHERE status IN ('RUNNING','PAUSED','CANCEL_REQUESTED'))
                        OR EXISTS(SELECT 1 FROM app.mrr_archive_manifest WHERE status IN ('PENDING','RUNNING'))
                        OR EXISTS(SELECT 1 FROM app.mrr_data_quality_run WHERE task_managed AND status IN ('PENDING','RUNNING','CANCEL_REQUESTED'))
                    """, Boolean.class);
                if (!Boolean.FALSE.equals(busy))
                    throw new BusinessException(409, "存在未完成的后台任务，请先安全停止任务");
                if (jdbc.update("INSERT INTO app.mrr_backend_restart_audit(actor_user_id,boot_id) VALUES (?,?)",
                        actor.getId(), bootId) != 1) throw new IllegalStateException("重启审计写入失败");
            });
        } catch (RuntimeException failure) {
            if (acquired[0]) gate.abort();
            throw failure;
        }
        // Only dispatch after the audit transaction committed. No retry on uncertain dispatch.
        var outcome = launcher.request();
        if (outcome == BackendRestartLauncher.Outcome.NOT_STARTED) {
            gate.abort();
            throw new BusinessException(503, "无法启动运维重启任务");
        }
        return Map.of("bootId", bootId, "accepted", outcome == BackendRestartLauncher.Outcome.ACCEPTED,
                "uncertain", outcome == BackendRestartLauncher.Outcome.UNKNOWN);
    }
}
