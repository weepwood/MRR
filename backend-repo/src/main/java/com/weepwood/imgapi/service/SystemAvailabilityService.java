package com.weepwood.imgapi.service;

import com.weepwood.imgapi.repository.SystemAvailabilityRepository;
import com.weepwood.imgapi.repository.SystemAvailabilityRepository.Period;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class SystemAvailabilityService {

    private static final Logger logger = LoggerFactory.getLogger(SystemAvailabilityService.class);
    private static final String STATUS_UP = "UP";
    private static final String STATUS_DOWN = "DOWN";
    private static final String STATUS_NO_DATA = "NO_DATA";
    private static final String FRONTEND_HEALTH_BODY = "MRR_FRONTEND_OK";

    private final SystemAvailabilityRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionOperations transactions;
    private final boolean enabled;
    private final Duration heartbeatTimeout;
    private final Duration requestTimeout;
    private final String frontendHealthUrl;
    private final int retentionDays;
    private final ZoneId zoneId;
    private final HttpClient httpClient;
    private record RetentionSuccess(long timestamp, int deleted) {}
    private final AtomicReference<RetentionSuccess> retentionSuccess = new AtomicReference<>(new RetentionSuccess(0, 0));
    private final AtomicLong retentionFailures = new AtomicLong();
    private final AtomicLong retentionDeleted = new AtomicLong();

    @Autowired
    public void registerRetentionMetrics(MeterRegistry registry) {
        Gauge.builder("mrr.status.retention.enabled", this, service -> service.enabled ? 1 : 0)
                .description("Availability retention scheduling enabled").register(registry);
        Gauge.builder("mrr.status.retention.last.success.timestamp", retentionSuccess, value -> value.get().timestamp())
                .description("Last successful retention batch Unix epoch seconds; zero before first success").register(registry);
        Gauge.builder("mrr.status.retention.last.deleted", retentionSuccess, value -> value.get().deleted())
                .description("Rows removed in last successful retention batch").register(registry);
        Gauge.builder("mrr.status.retention.deleted", retentionDeleted, AtomicLong::get)
                .description("Availability history rows removed since process start").register(registry);
        Gauge.builder("mrr.status.retention.failures", retentionFailures, AtomicLong::get)
                .description("Retention batch failures since process start").register(registry);
    }


    public SystemAvailabilityService(
            SystemAvailabilityRepository repository,
            JdbcTemplate jdbcTemplate,
            TransactionOperations transactions,
            @Value("${app.status.enabled:true}") boolean enabled,
            @Value("${app.status.heartbeat-timeout-ms:120000}") long heartbeatTimeoutMs,
            @Value("${app.status.request-timeout-ms:3000}") long requestTimeoutMs,
            @Value("${app.status.frontend-health-url:}") String frontendHealthUrl,
            @Value("${app.status.retention-days:365}") int retentionDays,
            @Value("${app.status.zone-id:Asia/Shanghai}") String zoneId
    ) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
        this.transactions = transactions;
        this.enabled = enabled;
        this.heartbeatTimeout = Duration.ofMillis(Math.max(1_000L, heartbeatTimeoutMs));
        this.requestTimeout = Duration.ofMillis(Math.max(500L, requestTimeoutMs));
        this.frontendHealthUrl = frontendHealthUrl == null ? "" : frontendHealthUrl.trim();
        this.retentionDays = Math.max(1, retentionDays);
        this.zoneId = ZoneId.of(zoneId);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(this.requestTimeout)
                .build();
    }

    @PreDestroy
    public void shutdown() {
        httpClient.shutdownNow();
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void initialize() {
        if (!enabled) {
            logger.info("System availability history is disabled");
            return;
        }

        try {
            runHeartbeatCycle();
            logger.info("System availability history initialized");
        } catch (Exception exception) {
            logger.warn("Unable to initialize system availability history: {}", exception.getClass().getSimpleName());
        }
    }

    @Scheduled(
            fixedDelayString = "${app.status.check-interval-ms:60000}",
            initialDelayString = "${app.status.initial-delay-ms:60000}"
    )
    public synchronized void heartbeat() {
        if (!enabled) {
            return;
        }

        try {
            runHeartbeatCycle();
        } catch (Exception exception) {
            // 数据库不可用时无法即时写入 DOWN；恢复后会根据最后心跳缺口补录停机区间。
            logger.warn("Unable to persist system availability heartbeat: {}", exception.getClass().getSimpleName());
        }
    }

    public Map<String, Object> getSummary(int requestedDays) {
        int days = normalizeDays(requestedDays);
        Instant rangeEnd = Instant.now();
        Instant rangeStart = windowStart(rangeEnd, days);
        List<Period> periods = repository.findOverlapping(rangeStart, rangeEnd);
        // 以同一份查询快照判断当前状态和覆盖时长，避免状态切换时两次读取不一致。
        Optional<Period> latest = periods.stream().filter(period -> period.endedAt() == null).findFirst();
        Optional<Period> current = latest.filter(period -> enabled && !expired(period, rangeEnd));
        DurationSummary durationSummary = summarize(periods, rangeStart, rangeEnd);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("currentStatus", current.map(Period::status).orElse(STATUS_NO_DATA));
        result.put("currentStatusSince", current.map(Period::startedAt).orElse(null));
        result.put("lastCheckedAt", latest.map(Period::lastHeartbeatAt).orElse(null));
        result.put("heartbeatExpired", enabled && latest.filter(period -> expired(period, rangeEnd)).isPresent());
        result.put("monitoringEnabled", enabled);
        result.put("frontendChecked", !frontendHealthUrl.isBlank());
        result.put("zoneId", zoneId.getId());
        result.put("rangeStartedAt", rangeStart);
        result.put("rangeEndedAt", rangeEnd);
        result.put("days", days);
        result.put("uptimePercentage", durationSummary.uptimePercentage());
        result.put("monitoredSeconds", durationSummary.coverageSeconds());
        result.put("downtimeSeconds", durationSummary.downtimeSeconds());
        return result;
    }

    public List<Map<String, Object>> getDaily(int requestedDays) {
        int days = normalizeDays(requestedDays);
        Instant rangeEnd = Instant.now();
        Instant rangeStart = windowStart(rangeEnd, days);
        LocalDate firstDay = rangeStart.atZone(zoneId).toLocalDate();
        List<Period> periods = repository.findOverlapping(rangeStart, rangeEnd);
        List<Map<String, Object>> result = new ArrayList<>(days);

        for (int offset = 0; offset < days; offset++) {
            LocalDate date = firstDay.plusDays(offset);
            Instant dayStart = date.atStartOfDay(zoneId).toInstant();
            Instant dayEnd = date.plusDays(1).atStartOfDay(zoneId).toInstant();
            if (dayEnd.isAfter(rangeEnd)) {
                dayEnd = rangeEnd;
            }

            DurationSummary summary = summarize(periods, dayStart, dayEnd);
            String status = !summary.observed()
                    ? STATUS_NO_DATA
                    : summary.hadOutage() ? STATUS_DOWN : STATUS_UP;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", date);
            item.put("status", status);
            item.put("uptimePercentage", summary.uptimePercentage());
            item.put("monitoredSeconds", summary.coverageSeconds());
            item.put("downtimeSeconds", summary.downtimeSeconds());
            result.add(item);
        }

        return result;
    }

    public List<Map<String, Object>> getMinuteAvailability() {
        Instant currentMinute = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Instant rangeStart = currentMinute.minus(1_439, ChronoUnit.MINUTES);
        Instant rangeEnd = currentMinute.plus(1, ChronoUnit.MINUTES);
        return buildMinuteAvailability(rangeStart, rangeEnd);
    }

    public List<Map<String, Object>> getMinuteAvailability(LocalDate date) {
        if (date == null) {
            return getMinuteAvailability();
        }

        Instant rangeStart = date.atStartOfDay(zoneId).toInstant();
        Instant rangeEnd = date.plusDays(1).atStartOfDay(zoneId).toInstant();
        return buildMinuteAvailability(rangeStart, rangeEnd);
    }

    private List<Map<String, Object>> buildMinuteAvailability(Instant rangeStart, Instant rangeEnd) {
        Instant now = Instant.now();
        int count = Math.toIntExact(ChronoUnit.MINUTES.between(rangeStart, rangeEnd));
        String[] states = new String[count];
        java.util.Arrays.fill(states, STATUS_NO_DATA);
        // 按实际相交的分钟填充，异常优先。当地换夏令时的日子不一定是 1440 分钟。
        for (Period period : repository.findOverlapping(rangeStart, rangeEnd)) {
            Instant start = max(period.startedAt(), rangeStart);
            Instant end = observedEnd(period, min(rangeEnd, now));
            if (!end.isAfter(start)) continue;
            int first = (int) ChronoUnit.MINUTES.between(rangeStart, start);
            int last = (int) ChronoUnit.MINUTES.between(rangeStart, end.minusNanos(1));
            for (int index = first; index <= last; index++) {
                if (!STATUS_DOWN.equals(states[index])) states[index] = period.status();
            }
        }
        List<Map<String, Object>> result = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            result.add(Map.of("startedAt", rangeStart.plus(index, ChronoUnit.MINUTES), "status", states[index]));
        }
        return result;
    }

    public List<Map<String, Object>> getIncidents(int requestedDays) {
        int days = normalizeDays(requestedDays);
        Instant rangeEnd = Instant.now();
        Instant rangeStart = windowStart(rangeEnd, days);
        List<Map<String, Object>> incidents = new ArrayList<>();

        for (Period period : repository.findOverlapping(rangeStart, rangeEnd)) {
            if (!STATUS_DOWN.equals(period.status())) {
                continue;
            }

            Instant startedAt = max(period.startedAt(), rangeStart);
            Instant endedAt = observedEnd(period, rangeEnd);
            if (!endedAt.isAfter(startedAt)) continue;
            boolean lost = period.endedAt() == null && (!enabled || expired(period, rangeEnd));
            boolean ongoing = period.endedAt() == null && !lost;
            Map<String, Object> incident = new LinkedHashMap<>();
            incident.put("startedAt", startedAt);
            incident.put("endedAt", ongoing ? null : endedAt);
            incident.put("durationSeconds", positiveSeconds(startedAt, endedAt));
            incident.put("ongoing", ongoing);
            incident.put("observationLost", lost);
            incident.put("reason", sanitizeReason(period.reason()));
            incidents.add(incident);
        }

        incidents.sort((left, right) -> ((Instant) right.get("startedAt")).compareTo((Instant) left.get("startedAt")));
        return incidents;
    }

    public Map<String, Object> ping() {
        return Map.of(
                "status", STATUS_UP,
                "timestamp", Instant.now()
        );
    }

    /** Separate autocommit maintenance statement; a failed cleanup cannot roll back a heartbeat. */
    @Scheduled(fixedDelayString = "${app.status.retention-cleanup-interval-ms:3600000}",
            initialDelayString = "${app.status.retention-cleanup-initial-delay-ms:300000}")
    public void cleanupHistory() {
        if (!enabled) return;
        try {
            int deleted = repository.deleteEndedBefore(Instant.now().minus(retentionDays, ChronoUnit.DAYS));
            retentionDeleted.addAndGet(deleted);
            retentionSuccess.set(new RetentionSuccess(Instant.now().getEpochSecond(), deleted));
            logger.info("Availability history retention batch completed: deleted={}", deleted);
        } catch (Exception failure) {
            retentionFailures.incrementAndGet();
            logger.warn("Availability history retention batch failed: {}", failure.getClass().getSimpleName());
        }
    }

    private void runHeartbeatCycle() {
        // 探测期间不持有写事务。补录和本次状态任一步失败，整次回滚后再由调用方记录告警。
        HealthResult health = checkCurrentStatus();
        Instant now = Instant.now();
        transactions.executeWithoutResult(ignored -> {
            reconcileHeartbeatGap(now);
            recordCurrentStatus(now, health);
        });
    }

    private void reconcileHeartbeatGap(Instant now) {
        Optional<Period> currentOptional = repository.findOpenPeriod();
        if (currentOptional.isEmpty()) {
            return;
        }

        Period current = currentOptional.get();
        Instant inferredDownAt = current.lastHeartbeatAt().plus(heartbeatTimeout);
        if (!STATUS_UP.equals(current.status()) || !inferredDownAt.isBefore(now)) {
            return;
        }

        repository.close(current.id(), inferredDownAt);
        repository.insertOpen(STATUS_DOWN, inferredDownAt, now, "服务心跳中断");
    }

    private void recordCurrentStatus(Instant now, HealthResult healthResult) {
        Optional<Period> currentOptional = repository.findOpenPeriod();
        if (currentOptional.isEmpty()) {
            repository.insertOpen(healthResult.status(), now, now, healthResult.reason());
            return;
        }

        Period current = currentOptional.get();
        if (current.status().equals(healthResult.status())) {
            repository.updateHeartbeat(current.id(), now, healthResult.reason());
            return;
        }

        repository.close(current.id(), now);
        repository.insertOpen(healthResult.status(), now, now, healthResult.reason());
    }

    private HealthResult checkCurrentStatus() {
        try {
            Integer value = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            if (value == null || value != 1) {
                return HealthResult.down("数据库健康检查失败");
            }
        } catch (Exception exception) {
            return HealthResult.down("数据库连接失败");
        }

        if (frontendHealthUrl.isBlank()) {
            return HealthResult.up();
        }

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(frontendHealthUrl))
                    .timeout(requestTimeout)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || !response.body().contains(FRONTEND_HEALTH_BODY)) {
                return HealthResult.down("前端服务健康检查失败");
            }
        } catch (Exception exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return HealthResult.down("前端服务无法访问");
        }

        return HealthResult.up();
    }

    private Instant windowStart(Instant end, int days) {
        return end.atZone(zoneId).toLocalDate().minusDays(days - 1L).atStartOfDay(zoneId).toInstant();
    }

    private boolean expired(Period period, Instant now) {
        return period.lastHeartbeatAt().plus(heartbeatTimeout).isBefore(now);
    }

    // 只统计已确认的区间。缺口由下一次心跳事务补录，读取不写库，也不提前判定恢复。
    private Instant observedEnd(Period period, Instant end) {
        if (period.endedAt() != null) return min(period.endedAt(), end);
        Instant cutoff = enabled ? period.lastHeartbeatAt().plus(heartbeatTimeout) : period.lastHeartbeatAt();
        return min(cutoff, end);
    }

    private DurationSummary summarize(List<Period> periods, Instant rangeStart, Instant rangeEnd) {
        long coverage = 0;
        long downtime = 0;
        for (Period period : periods) {
            Instant start = max(period.startedAt(), rangeStart);
            Instant end = observedEnd(period, rangeEnd);
            if (!end.isAfter(start)) continue;
            long nanos = Duration.between(start, end).toNanos();
            coverage += nanos;
            if (STATUS_DOWN.equals(period.status())) downtime += nanos;
        }
        Double percentage = coverage == 0 ? null : roundPercentage((coverage - downtime) * 100.0 / coverage);
        return new DurationSummary(Math.round(coverage / 1e9), Math.round(downtime / 1e9), percentage, coverage > 0, downtime > 0);
    }

    private int normalizeDays(int requestedDays) {
        return Math.max(1, Math.min(requestedDays, 365));
    }

    private static long positiveSeconds(Instant startedAt, Instant endedAt) {
        if (!endedAt.isAfter(startedAt)) {
            return 0;
        }
        return Math.round(Duration.between(startedAt, endedAt).toNanos() / 1e9);
    }

    private static Instant max(Instant left, Instant right) {
        return left.isAfter(right) ? left : right;
    }

    private static Instant min(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    private static double roundPercentage(double value) {
        return Math.round(value * 1_000.0) / 1_000.0;
    }

    private static String sanitizeReason(String reason) {
        return switch (reason == null ? "" : reason) {
            case "服务心跳中断", "数据库健康检查失败", "数据库连接失败", "前端服务健康检查失败", "前端服务无法访问" -> reason;
            default -> "服务不可用";
        };
    }

    private record HealthResult(String status, String reason) {
        private static HealthResult up() {
            return new HealthResult(STATUS_UP, null);
        }

        private static HealthResult down(String reason) {
            return new HealthResult(STATUS_DOWN, reason);
        }
    }

    private record DurationSummary(long coverageSeconds, long downtimeSeconds, Double uptimePercentage,
                                   boolean observed, boolean hadOutage) {
    }
}
