package com.weepwood.imgapi.dto.resp;

import lombok.Getter;
import lombok.Setter;

@Setter
@Getter
public class MigrationStatisticsDTO {
    private long totalCount;
    private long migratedCount;
    private long pendingCount;
    private long failedCount;
    private long retryWaitCount;
    private long migratingCount;
    private long waitingSjhCount;
    private double percentage;
}
