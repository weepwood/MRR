package com.weepwood.imgapi.dto.resp;

import java.util.List;
import java.util.Map;

public record UserOperationReport(
        String startTime, String endTime, long total, long denied, long failed,
        Map<String, String> labels, List<Count> actions, List<Count> accounts, List<Row> rows, boolean hasMore,
        Analysis analysis, Alerts alerts) {
    public record Count(String value, long count) {}
    public record Row(String id, String time, String username, String clientIp, String requestId,
                      String action, String outcome, String status, String target, String note, boolean inferred, List<Change> changes) {}
    public record Source(long id, java.time.LocalDateTime time, String username, String clientIp, String requestId,
                         String action, String outcome, String status, String target, String description, boolean inferred) {}
    public record Aggregate(String kind, String value, long amount, long denied, long failed,
                            long exports, long downloads, long changes) {}
    public record Change(String field, String before, String after) {}
    public record Day(String date, long amount, long exports, long downloads) {}
    public record Analysis(List<Day> days, List<Count> hours, long exports, long downloads, long changes) {}
    public record Rules(int queries, int downloads, int denied) {}
    public record Alert(String username, String rule, long amount, String firstTime, String lastTime, String requestId) {}
    public record Alerts(Rules rules, List<Alert> items, boolean hasMore) {}
    public record Watch(String startTime, String endTime, int count, boolean hasMore) {}
}
