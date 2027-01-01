package com.weepwood.imgapi.service;

import com.weepwood.imgapi.utils.PaginationUtils;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.dto.resp.SystemErrorOverviewDTO;
import com.weepwood.imgapi.entity.SystemErrorEvent;
import com.weepwood.imgapi.mapper.SystemErrorEventMapper;
import com.weepwood.imgapi.utils.RuntimeErrorSanitizer;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class SystemErrorEventService {

    // 使用本类自己的 logger：capture() 会跳过 SELF_LOGGER_PREFIX 前缀的事件，不会形成回灌循环。
    private static final Logger logger = LoggerFactory.getLogger(SystemErrorEventService.class);

    private static final int MAX_QUEUE_SIZE = 5_000;
    private static final int MAX_FLUSH_SIZE = 250;
    private static final Set<String> ALLOWED_LEVELS = Set.of("WARN", "ERROR");
    private static final Set<String> ALLOWED_STATUSES = Set.of("OPEN", "ACKNOWLEDGED", "RESOLVED");
    private static final String SELF_LOGGER_PREFIX = SystemErrorEventService.class.getName();

    private final SystemErrorEventMapper mapper;
    private final Object queueLock = new Object();
    // The head stays in the queue until the database acknowledges it.
    private final Deque<SystemErrorEvent> pending = new ArrayDeque<>();
    private long droppedEvents;
    private boolean flushing;
    private final ThreadLocal<Boolean> persistenceInProgress = new ThreadLocal<>();
    private volatile boolean accepting = true;

    public SystemErrorEventService(SystemErrorEventMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 日志线程只做脱敏、指纹计算和入队，不在业务线程同步访问数据库。
     */
    public void capture(ILoggingEvent loggingEvent) {
        if (!accepting
                || Boolean.TRUE.equals(persistenceInProgress.get())
                || loggingEvent == null
                || loggingEvent.getLevel().toInt() < Level.WARN_INT) {
            return;
        }
        String loggerName = loggingEvent.getLoggerName();
        if (loggerName != null && loggerName.startsWith(SELF_LOGGER_PREFIX)) {
            return;
        }
        String formattedMessage = com.weepwood.imgapi.config.PrivateJsonLogEncoder.safeMessage(loggerName,
                loggingEvent.getMessage(),
                loggingEvent.getArgumentArray() != null && loggingEvent.getArgumentArray().length > 0);
        if (loggerName != null
                && loggerName.endsWith("GlobalExceptionHandler")
                && formattedMessage != null
                && (formattedMessage.startsWith("业务异常") || formattedMessage.startsWith("客户端输入异常"))) {
            return;
        }

        IThrowableProxy throwableProxy = loggingEvent.getThrowableProxy();
        String exceptionType = throwableProxy == null ? null : throwableProxy.getClassName();
        String rawStackTrace = com.weepwood.imgapi.config.PrivateJsonLogEncoder.safeStack(throwableProxy);
        String summary = RuntimeErrorSanitizer.sanitizeSummary(
                formattedMessage == null || formattedMessage.isBlank()
                        ? (exceptionType == null ? "未提供错误消息" : exceptionType)
                        : formattedMessage
        );

        SystemErrorEvent event = new SystemErrorEvent();
        var identity = com.weepwood.imgapi.utils.RuntimeLogIdentity.of(loggingEvent);
        event.setProjectionEventId(identity.eventId().toString());
        event.setErrorId(identity.errorId());
        event.setLevel(loggingEvent.getLevel().toString());
        event.setModule(resolveModule(loggerName));
        event.setLoggerName(loggerName == null ? "unknown" : loggerName);
        event.setExceptionType(exceptionType);
        event.setMessageSummary(summary);
        event.setStackTrace(RuntimeErrorSanitizer.sanitizeStackTrace(rawStackTrace));
        event.setRequestId(loggingEvent.getMDCPropertyMap().get("requestId"));
        event.setThreadName(loggingEvent.getThreadName());
        LocalDateTime occurredAt = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(loggingEvent.getTimeStamp()), java.time.ZoneId.systemDefault());
        event.setFirstSeenAt(occurredAt);
        event.setLastSeenAt(occurredAt);
        event.setFingerprint(RuntimeErrorSanitizer.fingerprint(
                event.getLevel(), event.getLoggerName(), event.getExceptionType(), event.getMessageSummary()
        ));
        synchronized (queueLock) {
            if (!accepting) return;
            if (pending.size() >= MAX_QUEUE_SIZE) {
                droppedEvents++;
            } else {
                pending.addLast(event);
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.runtime-errors.flush-interval-ms:2000}")
    public void flushPending() {
        final int budget;
        final long dropped;
        synchronized (queueLock) {
            if (!accepting || flushing) return;
            flushing = true;
            budget = Math.min(pending.size(), MAX_FLUSH_SIZE);
            dropped = droppedEvents;
            droppedEvents = 0;
        }
        persistenceInProgress.set(true);
        try {
            if (dropped > 0) {
                logger.warn("运行错误事件队列已满，丢弃事件数量: {}", dropped);
            }
            for (int index = 0; index < budget; index++) {
                final SystemErrorEvent event;
                synchronized (queueLock) {
                    if (!accepting || pending.isEmpty()) break;
                    event = pending.getFirst();
                }
                try {
                    // Never hold the queue lock during database I/O.
                    mapper.upsert(event);
                } catch (RuntimeException exception) {
                    // Preserve the original head and receipt for the next flush.
                    logger.warn("运行错误事件持久化失败: {}", exception.getClass().getSimpleName());
                    break;
                }
                synchronized (queueLock) {
                    if (!accepting) break;
                    pending.removeFirst();
                }
            }
        } finally {
            persistenceInProgress.remove();
            synchronized (queueLock) {
                flushing = false;
            }
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<SystemErrorEvent> searchPage(
            String keyword, String level, String status, String module, LocalDateTime since, int page, int size) {
        var rows = search(keyword, level, status, module, since, page, size);
        long total = PaginationUtils.resolveTotal(page, size, rows.size(),
                () -> count(keyword, level, status, module, since));
        return PageResult.of(rows, total, page, size);
    }

    public List<SystemErrorEvent> search(
            String keyword,
            String level,
            String status,
            String module,
            LocalDateTime since,
            int page,
            int size
    ) {
        List<SystemErrorEvent> events = mapper.search(
                normalize(keyword),
                normalizeAllowed(level, ALLOWED_LEVELS, "日志级别"),
                normalizeAllowed(status, ALLOWED_STATUSES, "处理状态"),
                normalize(module),
                since,
                size,
                PaginationUtils.calculateOffset(page, size)
        );
        events.forEach(this::privateRead);
        return events;
    }

    public long count(String keyword, String level, String status, String module, LocalDateTime since) {
        return mapper.count(
                normalize(keyword),
                normalizeAllowed(level, ALLOWED_LEVELS, "日志级别"),
                normalizeAllowed(status, ALLOWED_STATUSES, "处理状态"),
                normalize(module),
                since
        );
    }

    public SystemErrorEvent findById(long id) {
        return privateRead(mapper.findById(id));
    }

    private SystemErrorEvent privateRead(SystemErrorEvent event) {
        if (event == null) return null;
        event.setMessageSummary(com.weepwood.imgapi.config.PrivateJsonLogEncoder.safeStoredMessage(event.getMessageSummary()));
        event.setStackTrace(com.weepwood.imgapi.config.PrivateJsonLogEncoder.safeStoredStack(event.getStackTrace()));
        // 线程名不含业务字段（ADR-0002 口径：真实取值带空格括号属正常），展示真实值比 [HIDDEN]
        // 更利于排障——HTTP 线程、线程池与定时任务的区分正是线程名的价值，伪造占位反而误导。
        return event;
    }

    public SystemErrorOverviewDTO overview() {
        return mapper.overview();
    }

    /** 错误中心模块筛选项：去重后的模块名，量级小（模块=logger 一级前缀），可直接全量返回。 */
    public List<String> listModules() {
        return mapper.listModules();
    }

    public boolean updateStatus(long id, String status, String username) {
        String normalizedStatus = normalizeAllowed(status, ALLOWED_STATUSES, "处理状态");
        return mapper.updateStatus(id, normalizedStatus, normalize(username)) > 0;
    }

    @PreDestroy
    public void destroy() {
        final int unconfirmed;
        final long dropped;
        synchronized (queueLock) {
            if (!accepting) return;
            accepting = false;
            // Includes the in-flight head, whose database outcome may still be unknown.
            unconfirmed = pending.size();
            dropped = droppedEvents;
            pending.clear();
            droppedEvents = 0;
        }
        // Do not access the database or wait for the in-flight write during destruction.
        if (unconfirmed > 0) logger.warn("运行错误事件关闭时未确认数量: {}；可人工查看脱敏日志文件核对", unconfirmed);
        if (dropped > 0) logger.warn("运行错误事件队列已满，丢弃事件数量: {}", dropped);
    }

    private String resolveModule(String loggerName) {
        if (loggerName == null || loggerName.isBlank()) {
            return "unknown";
        }
        String prefix = "com.weepwood.imgapi.";
        if (!loggerName.startsWith(prefix)) {
            int separator = loggerName.indexOf('.');
            return separator > 0 ? loggerName.substring(0, separator) : loggerName;
        }
        String remainder = loggerName.substring(prefix.length());
        int separator = remainder.indexOf('.');
        return separator > 0 ? remainder.substring(0, separator) : remainder;
    }

    private String normalizeAllowed(String value, Set<String> allowed, String fieldName) {
        String normalized = normalize(value);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new IllegalArgumentException(fieldName + "不受支持");
        }
        return normalized;
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
