package com.weepwood.imgapi.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 为健康检查、临时文件清理和数据质量任务提供隔离的调度线程，
 * 避免单个慢任务阻塞全部后台作业。
 * <p>
 * 数据质量检查（单次最长 180 秒）、访问日志分区维护/复制等长任务仍运行在调度线程上，
 * 默认 8 个线程为 31 个定时任务留出余量；可用 {@code mrr.scheduler.pool-size} 调整。
 * </p>
 */
@Configuration
public class SchedulingConfig {

    private final int poolSize;

    public SchedulingConfig(@Value("${mrr.scheduler.pool-size:8}") int poolSize) {
        this.poolSize = Math.max(1, poolSize);
    }

    @Bean
    public TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix("mrr-scheduler-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }
}
