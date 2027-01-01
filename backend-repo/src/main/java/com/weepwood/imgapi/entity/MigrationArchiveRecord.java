package com.weepwood.imgapi.entity;

import lombok.Data;
import java.util.Date;

/** Snapshot of one processing attempt in an automatic migration session. */
@Data
public class MigrationArchiveRecord {
    private Long id;
    private Long jobId;
    private Long archiveId;
    private String sjh;
    private String bah;
    private String status;
    private Integer retryRound;
    private long totalCount;
    private long migratedCount;
    private long initialMigratedCount;
    private long processedImages;
    private long failedImages;
    private long migratedBytes;
    private Date startedAt;
    private Date endedAt;
    private Date completedAt;
    private Date updatedAt;
}
