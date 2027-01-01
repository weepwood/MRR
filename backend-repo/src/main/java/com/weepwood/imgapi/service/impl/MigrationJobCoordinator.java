package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.req.MigrationJobRequest;
import com.weepwood.imgapi.entity.MigrationJob;
import com.weepwood.imgapi.mapper.MigrationJobMapper;
import org.springframework.dao.DataIntegrityViolationException;
import java.math.BigDecimal;
import java.util.Date;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import java.util.concurrent.atomic.AtomicBoolean;

final class MigrationJobCoordinator {
    private final MigrationJobMapper migrationJobMapper;
    private final MigrationJobPlanner planner;
    private final BooleanSupplier canSign;
    private final Executor executor;
    private final BiConsumer<Long,MigrationExecutionFence.Lease> worker;
    private final Runnable invalidate;

    MigrationJobCoordinator(MigrationJobMapper migrationJobMapper,
                            MigrationJobPlanner planner,
                            BooleanSupplier canSign,
                            Executor executor,
                            BiConsumer<Long,MigrationExecutionFence.Lease> worker,
                            Runnable invalidate) {
        this.migrationJobMapper = migrationJobMapper;
        this.planner = planner;
        this.canSign = canSign;
        this.executor = executor;
        this.worker = worker;
        this.invalidate = invalidate;
    }

    MigrationJob create(MigrationJobRequest request, int rate, MigrationExecutionFence.Lease lease) {
        var active=migrationJobMapper.findLatestActive();
        if(active!=null){active.setReused(true);return active;}
        if(migrationJobMapper.hasUnsettledImageClaims())
            throw new IllegalStateException("存在未确认图片领取，请先完成离线恢复");
        MigrationJob job = planner.plan(request, rate);
        if (job == null) return null;
        lease.check();
        try {
            if (migrationJobMapper.insert(job) != 1 || job.getId() == null || job.getId() <= 0) {
                throw new IllegalStateException("无法确认迁移任务编号，请核对任务状态");
            }
        } catch (DataIntegrityViolationException exception) {
            MigrationJob existing = migrationJobMapper.findLatestActive();
            if (existing != null) {
                existing.setReused(true);
                return existing;
            }
            throw exception;
        }

        dispatch(job.getId(), lease, false);
        return job;
    }

    MigrationJob pauseMigrationJob(Long id) {
        if(migrationJobMapper.requestPause(id)!=1) throw new IllegalStateException("仅运行中的自动任务可以暂停");
        return migrationJobMapper.findById(id);
    }

    MigrationJob resume(Long id, MigrationExecutionFence.Lease lease) {
        if(!canSign.getAsBoolean()) throw new IllegalStateException("请先检查 OSS 配置");
        if(migrationJobMapper.hasUnsettledImageClaims())
            throw new IllegalStateException("存在未确认的图片领取，请先确认执行器已停止并完成离线恢复");
        lease.check();
        if(migrationJobMapper.resumeAuto(id)!=1) throw new IllegalStateException("仅已安全暂停的自动任务可以继续");
        dispatch(id, lease, true);
        return migrationJobMapper.findById(id);
    }

    MigrationJob cancelMigrationJob(Long id) {
        MigrationJob job = migrationJobMapper.findById(id);
        if (job == null) {
            return null;
        }
        if ("auto".equals(job.getMode())) migrationJobMapper.requestAutoStop(id);
        else migrationJobMapper.requestCancel(id);
        return migrationJobMapper.findById(id);
    }

    private void dispatch(Long id, MigrationExecutionFence.Lease lease, boolean resume) {
        // Either the worker owns cleanup or submission failure does, even for inline executors.
        AtomicBoolean claimed = new AtomicBoolean();
        lease.dispatched();
        try {
            executor.execute(() -> {
                if (claimed.compareAndSet(false, true)) worker.accept(id, lease);
            });
        } catch (RuntimeException failure) {
            if (!claimed.compareAndSet(false, true)) {
                throw new IllegalStateException("任务已经开始执行，请核对任务状态", failure);
            }
            int updated;
            try {
                lease.check();
                updated = resume ? migrationJobMapper.restorePaused(id)
                        : migrationJobMapper.complete(id, "failed", 0, 0, 0, BigDecimal.ZERO,
                                "迁移执行器暂不可用，任务未启动，请稍后重新创建", new Date());
            } catch (RuntimeException uncertain) {
                throw new IllegalStateException("执行器暂不可用，请核对任务状态", uncertain);
            } finally {
                lease.close();
                invalidate.run();
            }
            if (updated != 1) throw new IllegalStateException("执行器暂不可用，请核对任务状态", failure);
            throw new IllegalStateException(resume ? "执行器暂不可用，任务仍保留暂停状态"
                    : "迁移执行器暂不可用，任务未启动，请稍后重试", failure);
        } catch (Error fatal) {
            if (claimed.compareAndSet(false, true)) lease.close();
            throw fatal;
        }
    }
}
