package com.weepwood.imgapi.entity;

import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

@Data
public class MigrationJob {
    private Long id;
    private String status;
    private String mode;
    private String scopeValue;
    private String migrationUnit;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String archivePlan;
    private String minSjh;
    private String maxSjh;
    private String currentArchiveSjh;
    private Long currentArchiveTotal;
    private Long currentArchiveMigrated;
    private Boolean pauseRequested;
    private String pauseReason;
    private Integer retryRound;
    private Date nextRetryAt;
    private Long activeProcessingMs;
    private Long observedAttempts;
    private Long sourceReadNanos;
    private Long sourceBytes;
    private Long objectCheckNanos;
    private Long putNanos;
    private Long putRequestedBytes;
    private Long putConfirmedBytes;
    private Long reusedBytes;
    private Long databaseNanos;
    private Long rateWaitNanos;
    private Long processedBytes;
    private Integer maxImagesPerSecond;
    private Integer imageConcurrency;
    private Long processedImages;
    private Long failedImages;
    private Long requestedCount;
    private Integer maxScanId;
    private Boolean cancelRequested;
    private Long totalCount;
    private Long processedCount;
    private Long failedCount;
    private BigDecimal rate;
    private String errorMessage;
    private String createdBy;
    private Date startedAt;
    private Date completedAt;
    private Date createdAt;
    private Date updatedAt;

    /** 仅用于接口返回，表示本次请求复用了已存在的活动任务。 */
    private Boolean reused;
}
