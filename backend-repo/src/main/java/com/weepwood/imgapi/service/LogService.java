package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.resp.ImageAuditAnalyticsDTO;
import com.weepwood.imgapi.dto.req.ImageAuditExportQuery;
import com.weepwood.imgapi.entity.Log;

import java.time.LocalDateTime;
import java.util.List;

public interface LogService {
    void saveLog(Log log);
    Log getLogById(Long id);
    List<Log> getAllLogs(int page, int size);
    List<Log> getLogsByClientIp(String clientIp, int page, int size);
    List<Log> getLogsByRequestUri(String requestUri, int page, int size);
    List<Log> searchLogs(String keyword, String username, String clientIp, String requestUri, String method, String responseStatus, String startTime, String endTime, int page, int size);
    List<Log> searchLogs(String keyword, String username, String clientIp, String requestUri, String method, String responseStatus,
                         String startTime, String endTime, int page, int size, LocalDateTime cursorAccessTime, Long cursorId);
    int getTotalLogCount();
    int getLogCountByClientIp(String clientIp);
    int getLogCountByRequestUri(String requestUri);
    int countSearchLogs(String keyword, String username, String clientIp, String requestUri, String method, String responseStatus, String startTime, String endTime);
    @FunctionalInterface
    interface AuditRowWriter {
        void write(Log log) throws java.io.IOException;
    }

    void streamImageAuditLogs(ImageAuditExportQuery filters, AuditRowWriter writer) throws java.io.IOException;

    List<Log> searchImageAuditLogs(String keyword, String username, String clientIp, String auditAction, String responseStatus, String startTime, String endTime, int page, int size);
    int countImageAuditLogs(String keyword, String username, String clientIp, String auditAction, String responseStatus, String startTime, String endTime);
    ImageAuditAnalyticsDTO getImageAuditAnalytics(String keyword, String username, String clientIp, String auditAction,
                                                  String responseStatus, String startTime, String endTime);

    /** 统计早于 cutoff 时间点的日志数量（保留清理导出用） */
    int countOlderThan(LocalDateTime cutoff);

    /** 保留期导出在单个只读快照中逐行脱敏，避免清理并发导致翻页遗漏。 */
    void streamOlderThan(LocalDateTime cutoff, AuditRowWriter writer) throws java.io.IOException;
}
