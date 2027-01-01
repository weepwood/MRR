package com.weepwood.imgapi.ocr;

import lombok.Data;
import java.time.LocalDateTime;

public final class OcrModels {
    private OcrModels() {}
    public record Config(String profile, String fingerprint, int timeout, int maxOutput, double lowConfidence) {
        public boolean meetsThreshold(Double confidence) {
            return confidence != null && lowConfidence >= 0 && lowConfidence <= 1
                    && confidence >= lowConfidence && confidence <= 1;
        }

        // 复用识别文字和版本，不沿用较宽松的质量判断，也不提升既有的低质量结果。
        public boolean confident(Fact fact) {
            return "SUCCEEDED".equals(fact.getStatus()) && meetsThreshold(fact.getConfidence());
        }
    }
    public record Create(String idempotencyKey, Integer scanId) {}
    public record JobView(String id, Long archiveId, String status, int plannedCount, int processedCount,
                          int ocrSuccessCount, int failedCount, boolean cancelRequested) {
        public static JobView from(Job job) {
            return new JobView(job.id, job.archiveId, job.status, job.plannedCount, job.processedCount,
                    job.ocrSuccessCount, job.failedCount, job.cancelRequested);
        }
    }
    public record FactView(Integer scanId, Long archiveId, String status, Double confidence, String resultVersion,
                           String contentHash, String engineVersion, LocalDateTime processedAt, String text) {}
    @Data public static class Job {
        private String id; private Long archiveId; private Long ownerUserId; private String createdBy;
        private String status; private String idempotencyKey; private Integer selectedScanId;
        private String configSnapshot; private String leaseToken; private LocalDateTime leaseUntil;
        private String ruleSetVersion; private String lexiconVersion;
        private String batchId;
        private int plannedCount; private int processedCount; private int ocrSuccessCount; private int failedCount;
        private boolean cancelRequested;
    }
    @Data public static class Item {
        private String jobId; private Integer scanId; private int originalType;
        private String status; private int attempts; private String failureCode;
        private String ocrResultVersion; private Integer suggestedType; private Double ruleScore;
        private long originalTypeVersion;
        private Double ocrConfidence;
    }
    @Data public static class Fact {
        private Integer scanId; private Long archiveId; private String status; private String engineVersion;
        private String resultVersion; private String modelChecksum; private String preprocessingVersion;
        private String ocrText; private String linesJson; private Double confidence; private String contentHash;
        private Integer imageWidth; private Integer imageHeight; private LocalDateTime processedAt;
        public boolean matchesSource(Long archive, String version, String hash) {
            return archive != null && archive.equals(archiveId)
                    && version != null && !version.isBlank() && version.equals(resultVersion)
                    && hash != null && !hash.isBlank() && hash.equals(contentHash)
                    && ("SUCCEEDED".equals(status) || "LOW_CONFIDENCE".equals(status));
        }

        public FactView view(boolean full) {
            return new FactView(scanId, archiveId, status, confidence, resultVersion, contentHash,
                    engineVersion, processedAt, full ? ocrText : null);
        }
    }
}
