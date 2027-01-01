package com.weepwood.imgapi.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;

@Data
@ConfigurationProperties(prefix = "archive.export")
public class ArchiveExportProperties {

    private String tempDirectory = Path.of(
            System.getProperty("java.io.tmpdir"), "mrr-archive-exports").toString();
    private long maxTotalBytes = 20L * 1024 * 1024 * 1024;
    private long maxFileBytes = 128L * 1024 * 1024;
    private Duration retention = Duration.ofHours(24);
    private Duration cleanupInterval = Duration.ofMinutes(15);
    private Duration recoveryInterval = Duration.ofSeconds(1);
    private int maxConcurrentDownloads = 8;
    private int maxConcurrentDownloadsPerUser = 2;
    private int workerCoreSize = 1;
    private int workerMaxSize = 2;
    private int workerQueueCapacity = 20;
    /** 整档元数据候选行预算，0 保持历史不限制张数的行为。独立于选页及输出字节配额。 */
    private int maxWholeArchiveItems;

    public void setMaxWholeArchiveItems(int maximum) {
        if (maximum < 0) throw new IllegalArgumentException("整档导出张数上限不能为负数");
        this.maxWholeArchiveItems = maximum;
    }

    private int asyncItemThreshold = 500;
    private long asyncEstimatedBytesThreshold = 1024L * 1024 * 1024;
    private int asyncSourceCountThreshold = 2;
    private long fallbackBytesPerImage = 5L * 1024 * 1024;
}
