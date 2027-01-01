package com.weepwood.imgapi.config;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulingConfigTest {

    @Test
    void defaultPoolLeavesHeadroomForLongRunningJobs() {
        ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) new SchedulingConfig(8).taskScheduler();
        scheduler.initialize();
        try {
            assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isGreaterThanOrEqualTo(8);
        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    void poolSizeIsClampedToAtLeastOne() {
        ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) new SchedulingConfig(0).taskScheduler();
        scheduler.initialize();
        try {
            assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(1);
        } finally {
            scheduler.shutdown();
        }
    }
}
