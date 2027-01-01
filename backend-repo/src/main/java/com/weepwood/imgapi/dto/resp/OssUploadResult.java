package com.weepwood.imgapi.dto.resp;

import lombok.Data;

@Data
public class OssUploadResult {
    private Integer scanId;
    private String ossUrl;
    private Long fileSize;
    private String checksumMd5;
    private String status;
    private String errorMessage;
    private Outcome outcome;

    /** Independent of the optional URL, which the gateway removes before serializing. */
    public enum Outcome {
        WRITTEN, REUSED, REGISTERED, CONFIRMED, DEFERRED, STALE, RETRY_WAIT, WAITING_SJH, FAILED;

        public boolean settled() {
            return this == WRITTEN || this == REUSED || this == REGISTERED || this == CONFIRMED;
        }
    }

    public Outcome getOutcome() {
        if (outcome != null) return outcome;
        // Untyped skips never prove that a migration is complete.
        return switch (status == null ? "" : status) {
            case "success" -> Outcome.CONFIRMED;
            case "skipped" -> Outcome.DEFERRED;
            case "retry_wait" -> Outcome.RETRY_WAIT;
            case "waiting_sjh" -> Outcome.WAITING_SJH;
            default -> Outcome.FAILED;
        };
    }

    public OssUploadResult(Integer scanId, String status, String errorMessage, Outcome outcome) {
        this(scanId, status, errorMessage);
        this.outcome = outcome;
    }

    public OssUploadResult() {}

    public OssUploadResult(Integer scanId, String status, String errorMessage) {
        this.scanId = scanId;
        this.status = status;
        this.errorMessage = errorMessage;
    }

}
