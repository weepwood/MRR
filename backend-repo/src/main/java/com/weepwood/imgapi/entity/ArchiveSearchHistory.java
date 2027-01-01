package com.weepwood.imgapi.entity;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ArchiveSearchHistory {
    /** History is a status summary, not a diagnostic log. */
    public static String safeFailureReason(boolean success) {
        return success ? "" : "查询失败";
    }

    private Long id;
    private Long userId;
    private String bah;
    private String sjh;
    private boolean success;
    private Integer imageCount;
    private Integer queryCount;
    private String failureReason;
    private boolean favorite;
    private LocalDateTime searchedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
