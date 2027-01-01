package com.weepwood.imgapi.dto.resp;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class LogRetentionCleanupResult {

    private boolean enabled;
    private boolean skipped;
    private boolean success;
    private String message;
    private int retentionDays;
    private int batchSize;
    private int maxBatchesPerRun;
    private LocalDateTime executedAt;
    private LocalDateTime cutoff;
    /** Acknowledged deletions only; a failed last batch may have committed. */
    private int deleted;
    private boolean deletionOutcomeUncertain;
    private int remainingOlderThanCutoff;
    /** False means the numeric remaining field is not an observation. */
    private boolean remainingCountKnown;
    private int batches;

}
