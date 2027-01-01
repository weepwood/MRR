package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.audit.OperationChanges;
import com.weepwood.imgapi.dto.resp.ImageAuditAnalyticsDTO;
import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.dto.req.ImageAuditExportQuery;
import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.service.LogService;
import com.weepwood.imgapi.utils.PaginationUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class LogServiceImpl implements LogService {

    private final LogMapper logMapper;

    public LogServiceImpl(LogMapper logMapper) {
        this.logMapper = logMapper;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveLog(Log log) {
        logMapper.insert(log);
    }

    @Override
    public Log getLogById(Long id) {
        return displayLog(logMapper.findById(id));
    }

    @Override
    public List<Log> getAllLogs(int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return privateLogs(logMapper.findAll(size, offset));
    }

    @Override
    public List<Log> getLogsByClientIp(String clientIp, int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return privateLogs(logMapper.findByClientIp(clientIp, size, offset));
    }

    @Override
    public List<Log> getLogsByRequestUri(String requestUri, int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return privateLogs(logMapper.findByRequestUri(requestUri, size, offset));
    }

    @Override
    public List<Log> searchLogs(String keyword, String username, String clientIp, String requestUri, String method, String responseStatus, String startTime, String endTime, int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return privateLogs(logMapper.search(keyword, username, clientIp, requestUri, method, responseStatus, startTime, endTime, size, offset));
    }

    @Override
    public List<Log> searchLogs(String keyword, String username, String clientIp, String requestUri, String method,
                                String responseStatus, String startTime, String endTime, int page, int size,
                                LocalDateTime cursorAccessTime, Long cursorId) {
        PaginationUtils.validatePageParams(page, size);
        if (cursorAccessTime == null || cursorId == null) {
            throw new IllegalArgumentException("游标时间与游标 ID 必须成对传入");
        }
        return privateLogs(logMapper.searchAfter(keyword, username, clientIp, requestUri, method, responseStatus,
                startTime, endTime, cursorAccessTime, cursorId, size));
    }

    @Override
    public int getTotalLogCount() {
        return logMapper.countAll();
    }

    @Override
    public int getLogCountByClientIp(String clientIp) {
        return logMapper.countByClientIp(clientIp);
    }

    @Override
    public int getLogCountByRequestUri(String requestUri) {
        return logMapper.countByRequestUri(requestUri);
    }

    @Override
    public int countSearchLogs(String keyword, String username, String clientIp, String requestUri, String method, String responseStatus, String startTime, String endTime) {
        return logMapper.countSearch(keyword, username, clientIp, requestUri, method, responseStatus, startTime, endTime);
    }

    @Override
    @Transactional(readOnly = true)
    public void streamImageAuditLogs(ImageAuditExportQuery filters, AuditRowWriter writer) throws java.io.IOException {
        // 单条查询持有同一快照。旧记录可能存原始目标，必须经过与排行榜一致的脱敏后再精确比较。
        try (var cursor = logMapper.streamImageAudit(filters)) {
            for (Log row : cursor) {
                Log safe = privateLog(row);
                if (filters.exactTarget() == null || filters.exactTarget().equals(safe.getAuditTarget())) {
                    writer.write(safe);
                }
            }
        }
    }

    @Override
    public List<Log> searchImageAuditLogs(String keyword, String username, String clientIp, String auditAction, String responseStatus, String startTime, String endTime, int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return privateLogs(logMapper.searchImageAudit(keyword, username, clientIp, auditAction, responseStatus, startTime, endTime, size, offset));
    }

    @Override
    public int countImageAuditLogs(String keyword, String username, String clientIp, String auditAction, String responseStatus, String startTime, String endTime) {
        return logMapper.countImageAudit(keyword, username, clientIp, auditAction, responseStatus, startTime, endTime);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ImageAuditAnalyticsDTO getImageAuditAnalytics(String keyword, String username, String clientIp,
                                                         String auditAction, String responseStatus,
                                                         String startTime, String endTime) {
        ImageAuditAnalyticsDTO analytics = logMapper.getImageAuditOverview(
                keyword, username, clientIp, auditAction, responseStatus, startTime, endTime);
        analytics.setTrend(logMapper.getImageAuditTrend(
                keyword, username, clientIp, auditAction, responseStatus, startTime, endTime));
        analytics.setTopUsers(logMapper.getTopImageAuditUsers(
                keyword, username, clientIp, auditAction, responseStatus, startTime, endTime));
        analytics.setTopTargets(logMapper.getTopImageAuditTargets(
                keyword, username, clientIp, auditAction, responseStatus, startTime, endTime));
        if (analytics.getTopTargets() != null) analytics.getTopTargets().forEach(target ->
                target.setLabel(com.weepwood.imgapi.utils.AuditPayloadSanitizer.protectedTarget(target.getLabel())));
        return analytics;
    }

    @Override
    public int countOlderThan(LocalDateTime cutoff) {
        return logMapper.countOlderThan(cutoff);
    }

    @Override
    @Transactional(readOnly = true)
    public void streamOlderThan(LocalDateTime cutoff, AuditRowWriter writer) throws java.io.IOException {
        try (var cursor = logMapper.streamOlderThan(cutoff)) {
            for (Log row : cursor) {
                writer.write(privateLog(row));
            }
        }
    }

    private List<Log> privateLogs(List<Log> rows) {
        if (rows == null) return List.of();
        rows.forEach(this::displayLog);
        return rows;
    }

    private Log displayLog(Log row) {
        Log log = privateLog(row);
        if (log != null) {
            log.setAuditDescription(OperationChanges.display(log.getAuditAction(), log.getAuditDescription()));
        }
        return log;
    }

    private Log privateLog(Log log) {
        if (log == null) return null;
        log.setQueryString(com.weepwood.imgapi.utils.AuditPayloadSanitizer.query(log.getQueryString()));
        log.setRequestBody(com.weepwood.imgapi.utils.AuditPayloadSanitizer.json(log.getRequestBody()));
        log.setRequestUri(log.getEndpointTemplate() == null ? "UNKNOWN" : log.getEndpointTemplate());
        log.setReferer("[REFERER OMITTED]");
        log.setUserAgent("[USER AGENT OMITTED]");
        if (log.getAuditAction() == null || !log.getAuditAction().startsWith("SETTING_")) {
            log.setAuditTarget(com.weepwood.imgapi.utils.AuditPayloadSanitizer.protectedTarget(log.getAuditTarget()));
        }
        log.setBah(null); log.setSjh(null); log.setPatientId(null);
        log.setErrorMessage(storedErrorMessage(log.getErrorMessage()));
        return log;
    }

    /**
     * 错误信息列只放行异常类名。
     *
     * <p>{@code LogInterceptor#formatError} 写入的本就是 {@code exception.getClass().getName()}，
     * 旧实现却一律替换成占位符，导致运维无法区分空指针、SQL 异常与超时。
     * 历史数据可能存过完整异常正文，因此只放行形如 {@code java.lang.IllegalStateException}
     * 的类名，其余仍整体隐藏。</p>
     */
    private String storedErrorMessage(String value) {
        if (value == null) return null;
        return value.matches("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
                ? value : "[ERROR MESSAGE OMITTED]";
    }

}
