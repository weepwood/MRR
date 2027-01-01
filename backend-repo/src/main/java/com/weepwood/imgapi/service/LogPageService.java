package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.Log;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;

/** 同一页的记录、匹配总数和下一页位置应来自同一快照。 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class LogPageService {
    private final LogService logs;

    public LogPageService(LogService logs) {
        this.logs = logs;
    }

    public PageResult<Log> all(int page, int size) {
        return PageResult.of(logs.getAllLogs(page, size), logs.getTotalLogCount(), page, size);
    }

    public PageResult<Log> byClientIp(String ip, int page, int size) {
        return PageResult.of(logs.getLogsByClientIp(ip, page, size), logs.getLogCountByClientIp(ip), page, size);
    }

    public PageResult<Log> byRequestUri(String uri, int page, int size) {
        return PageResult.of(logs.getLogsByRequestUri(uri, page, size), logs.getLogCountByRequestUri(uri), page, size);
    }

    public PageResult<Log> search(int page, int size, String keyword, String username, String clientIp,
                                  String requestUri, String method, String status, String start, String end,
                                  LocalDateTime cursorTime, Long cursorId) {
        boolean cursorMode = cursorTime != null;
        var fetched = cursorMode
                ? logs.searchLogs(keyword, username, clientIp, requestUri, method, status, start, end,
                        page, size + 1, cursorTime, cursorId)
                : logs.searchLogs(keyword, username, clientIp, requestUri, method, status, start, end, page, size);
        boolean hasMore = cursorMode && fetched.size() > size;
        var rows = hasMore ? new ArrayList<>(fetched.subList(0, size)) : fetched;
        int total = !cursorMode && page == 1 && rows.size() < size ? rows.size()
                : logs.countSearchLogs(keyword, username, clientIp, requestUri, method, status, start, end);
        var result = PageResult.of(rows, total, page, size);
        if (!rows.isEmpty() && (cursorMode ? hasMore : (long) page * size < total)) {
            Log last = rows.getLast();
            // 历史行可能缺少时间。保留页码翻页，不构造无法原样回传的游标。
            if (last.getAccessTime() != null && last.getId() != null && last.getId() > 0) {
                LocalDateTime time = LocalDateTime.ofInstant(last.getAccessTime().toInstant(), ZoneId.systemDefault());
                result.withNextCursor(time.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), last.getId());
            }
        }
        return result;
    }

    public PageResult<Log> imageAudit(int page, int size, String keyword, String username, String clientIp,
                                      String action, String status, String start, String end) {
        var rows = logs.searchImageAuditLogs(keyword, username, clientIp, action, status, start, end, page, size);
        int total = page == 1 && rows.size() < size ? rows.size()
                : logs.countImageAuditLogs(keyword, username, clientIp, action, status, start, end);
        return PageResult.of(rows, total, page, size);
    }
}
