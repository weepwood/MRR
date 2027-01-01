package com.weepwood.imgapi.scheduler;

import com.weepwood.imgapi.service.ArchiveExportJobService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class TempZipCleaner {
    private final ArchiveExportJobService exports;

    public TempZipCleaner(ArchiveExportJobService exports) {
        this.exports = exports;
    }

    // 旧的 ./temp 写入已下线。每日清理与周期清理共用任务到期时间和下载保护。
    @Scheduled(cron = "0 0 12 * * ?")
    public void cleanUpTempZips() {
        exports.cleanupExpiredFiles();
    }
}
