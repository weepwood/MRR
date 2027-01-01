package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.BackendRestartGate;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Service
public class DatabaseCheckService {
    public record Snapshot(String id, String status, Instant startedAt, Instant completedAt, String message,
                           List<DatabaseCheckReport.Guard> guards, List<DatabaseCheckReport.Finding> findings) {}
    private static final Snapshot EMPTY = new Snapshot(null, "IDLE", null, null, "", List.of(), List.of());
    private final DatabaseCheckQuery query;
    private final Executor executor;
    private final DeploymentReadinessService readiness;
    private final MaintenanceModeService maintenance;
    private final int seconds;
    private final boolean enabled;
    private final BackendRestartGate restartGate;
    private volatile boolean closing;
    // One transient, aggregate-only report for the current application instance. No patient rows or job table.
    private Run current;

    public DatabaseCheckService(DatabaseCheckQuery query, @Qualifier("databaseCheckExecutor") Executor executor,
                                DeploymentReadinessService readiness, MaintenanceModeService maintenance, BackendRestartGate restartGate,
                                @Value("${app.data-quality.run-budget-seconds:180}") int seconds,
                                @Value("${app.data-quality.async-enabled:true}") boolean enabled) {
        this.query = query;
        this.executor = executor;
        this.readiness = readiness;
        this.maintenance = maintenance;
        this.restartGate = restartGate;
        this.seconds = Math.clamp(seconds, 1, 600);
        this.enabled = enabled;
    }

    private boolean available() {
        return enabled && !closing && !readiness.isReadOnly() && !maintenance.isEnabled();
    }

    public synchronized Snapshot latest() {
        if (current != null && current.expired()) current = null;
        return current == null ? EMPTY : current.snapshot();
    }

    /** A cancellation request is not a completed transaction. Only the worker can finish a run. */
    public synchronized String drainState() {
        if (closing) return "UNKNOWN";
        return current == null ? "IDLE" : current.drainState();
    }

    public synchronized Snapshot start() {
        if (!available() || restartGate.isRestarting()) throw new BusinessException(503,"数据检查已暂停");
        if (current != null && current.active()) return current.snapshot();
        Run task = new Run();
        try {
            executor.execute(() -> execute(task));
        } catch (RejectedExecutionException ex) {
            throw new BusinessException(503,"检查服务繁忙，请稍后重试");
        }
        current = task;
        return task.snapshot();
    }

    private void execute(Run run) {
        try {
            if (!available()) throw new BusinessException(503,"检查暂停");
            run.ensureActive();
            var findings = query.execute(run, seconds);
            if (findings == null || findings.isEmpty()) throw new DatabaseCheckReport.Incomplete();
            run.finish("SUCCESS", "", findings);
        } catch (DatabaseCheckReport.Incomplete ex) {
            run.finish("FAILED","汇总核对失败，请核查来源计数、编号解析和结果完整性",List.of());
        } catch (CancellationException ex) {
            run.finish("CANCELLED","检查已取消",List.of());
        } catch (QueryTimeoutException | TransactionTimedOutException ex) {
            run.finish("FAILED","检查超时，请在低峰重试",List.of());
        } catch (BusinessException ex) {
            run.finish("FAILED",ex.getCode() == 409 || ex.getCode() == 429
                    ? "其他治理任务正在执行，请稍后重试" : "检查服务已暂停",List.of());
        } catch (RuntimeException ex) {
            run.finish("FAILED","检查未完成，请核对数据库版本、权限和负载",List.of());
        }
    }

    private Run requireCurrent(String id) {
        if (id == null || !id.equals(latest().id())) throw new BusinessException(409,"检查批次已变化，请刷新");
        return current;
    }

    public synchronized Snapshot cancel(String id) {
        Run task = requireCurrent(id);
        task.cancel();
        return task.snapshot();
    }

    public synchronized byte[] export(String id) {
        var snapshot = requireCurrent(id).snapshot();
        if (!"SUCCESS".equals(snapshot.status())) throw new BusinessException(409,"仅能导出已完成的检查");
        return DatabaseCheckReport.csv(snapshot.guards(),snapshot.findings());
    }

    @PreDestroy
    synchronized void shutdown() {
        closing = true;
        if (current != null) current.cancelIfActive();
    }

    static final class Run {
        private final String id = UUID.randomUUID().toString();
        private final Instant started = Instant.now();
        private Instant completed;
        private String status = "PREFLIGHT";
        private String message = "";
        private List<DatabaseCheckReport.Guard> guards = List.of();
        private List<DatabaseCheckReport.Finding> findings = List.of();
        private PreparedStatement statement;
        private boolean cancelled;

        synchronized boolean active() { return completed == null; }
        synchronized String drainState() {
            if (!active()) return "IDLE";
            return switch (status) {
                case "PREFLIGHT", "RUNNING", "CANCELLING" -> status;
                default -> "UNKNOWN";
            };
        }
        synchronized void cancelIfActive() {
            if (active()) cancel();
        }
        synchronized boolean expired() { return completed != null && completed.isBefore(Instant.now().minusSeconds(86400)); }
        synchronized Snapshot snapshot() { return new Snapshot(id,status,started,completed,message,guards,findings); }
        synchronized void ensureActive() {
            if (cancelled) throw new CancellationException();
        }
        synchronized void checked(List<DatabaseCheckReport.Guard> result, boolean blocked) {
            ensureActive();
            guards = result;
            if (blocked) throw new IllegalStateException("预检未通过");
            status = "RUNNING";
        }
        synchronized void bind(PreparedStatement ps) {
            ensureActive();
            statement = ps;
        }
        synchronized void unbind() { statement = null; }
        synchronized void cancel() {
            if (!active()) throw new BusinessException(409,"检查已结束");
            cancelled = true;
            status = "CANCELLING";
            if (statement != null) {
                try { statement.cancel(); }
                catch (SQLException ignored) { /* Keep the slot until the worker exits or times out. */ }
            }
        }
        synchronized void finish(String state, String note, List<DatabaseCheckReport.Finding> result) {
            status = cancelled ? "CANCELLED" : state;
            message = cancelled ? "检查已取消" : note;
            findings = cancelled ? List.of() : result;
            completed = Instant.now();
        }
    }
}
