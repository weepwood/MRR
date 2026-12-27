package com.zjcxph.imgapi.dto.resp;

import java.util.List;
import java.util.Map;

public record UserOperationReport(
        String startTime, String endTime, long total, long denied, long failed,
        Map<String, String> labels, List<Count> actions, List<Count> accounts, List<Row> rows, boolean hasMore) {
    public record Count(String value, long count) {}
    public record Row(String id, String time, String username, String clientIp, String requestId,
                      String action, String outcome, String status, String target, String note, boolean inferred) {}
    public record Source(long id, java.time.LocalDateTime time, String username, String clientIp, String requestId,
                         String action, String outcome, String status, String target, String description, boolean inferred) {}
    public record Aggregate(String kind, String value, long amount, long denied, long failed) {}
}
