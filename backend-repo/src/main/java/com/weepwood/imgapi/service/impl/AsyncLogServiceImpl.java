package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.service.AsyncLogService;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="mrr.audit.spool.enabled",havingValue="false",matchIfMissing=true)
public class AsyncLogServiceImpl implements AsyncLogService {
    private static final Logger logger = LoggerFactory.getLogger(AsyncLogServiceImpl.class);
    private static final int BATCH_SIZE = 50;
    // In-memory outage buffer only. It does not claim crash durability.
    static final int MAX_PENDING = 1000;
    private final LogMapper logMapper;
    private final ArrayDeque<Log> buffer = new ArrayDeque<>();
    private final ArrayDeque<Log> retries = new ArrayDeque<>();
    private final Object bufferLock = new Object();
    private final ReentrantLock flushLock = new ReentrantLock();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong retried = new AtomicLong();
    private int inFlight;
    private boolean databaseUnavailable;

    public AsyncLogServiceImpl(LogMapper logMapper) {
        this(logMapper, null);
    }

    @Autowired
    public AsyncLogServiceImpl(LogMapper logMapper, MeterRegistry metrics) {
        this.logMapper = logMapper;
        if (metrics != null) {
            metrics.gauge("mrr.audit.pending", this, AsyncLogServiceImpl::pendingCount);
            metrics.gauge("mrr.audit.dropped", dropped);
            metrics.gauge("mrr.audit.requeued", retried);
        }
    }

    public int pendingCount() {
        synchronized (bufferLock) { return buffer.size() + retries.size() + inFlight; }
    }

    public long droppedCount() { return dropped.get(); }

    @Override
    @Async("logAsyncExecutor")
    public void saveLogAsync(Log log) {
        if (log == null) return;
        boolean flush;
        synchronized (bufferLock) {
            if (buffer.size() + retries.size() + inFlight >= MAX_PENDING) {
                long total = dropped.incrementAndGet();
                if (total == 1 || total % 100 == 0) {
                    logger.error("Audit buffer capacity exceeded; droppedTotal={}", total);
                }
                return;
            }
            buffer.addLast(log);
            flush = buffer.size() >= BATCH_SIZE && !databaseUnavailable;
        }
        if (flush) flushOne(false);
    }

    @Override
    @Async("logAsyncExecutor")
    @Transactional(rollbackFor = Exception.class)
    public void batchSaveLogsAsync(List<Log> logs) {
        if (logs == null || logs.isEmpty()) return;
        // Explicit transactional caller retains its exception/rollback contract.
        logMapper.batchInsert(logs);
    }

    private void flushOne(boolean scheduled) {
        if (!flushLock.tryLock()) return;
        try {
            int retryCount;
            synchronized (bufferLock) {
                if (!scheduled && (databaseUnavailable || buffer.size() < BATCH_SIZE)) return;
                // Share one timer budget. Producers never trigger a retry of rejected records.
                retryCount = scheduled ? Math.min(retries.size(), Math.max(BATCH_SIZE / 2, BATCH_SIZE - buffer.size())) : 0;
            }
            if (retryCount > 0 && !flushBatch(retries, retryCount)) return;
            flushBatch(buffer, BATCH_SIZE - retryCount);
        } finally {
            flushLock.unlock();
        }
    }

    // Only the flushLock owner removes rows. A false result stops the current flush on an outage.
    private boolean flushBatch(ArrayDeque<Log> source, int limit) {
        List<Log> batch = new ArrayList<>(limit);
        synchronized (bufferLock) {
            while (batch.size() < limit && !source.isEmpty()) batch.add(source.removeFirst());
            inFlight = batch.size();
        }
        if (batch.isEmpty()) return true;

        List<Log> failed = new ArrayList<>();
        boolean available = true;
        try {
            // A retired partition layout may not have a global unique request_id.
            // Verify uncertain writes BEFORE trying a batch again, not only on duplicate key.
            if (source == retries) batch.removeIf(this::confirmed);
            if (!batch.isEmpty()) logMapper.batchInsert(batch);
        } catch (RuntimeException failure) {
            if (unavailable(failure)) {
                failed.addAll(batch);
                available = false;
            } else {
                available = retryIndividually(batch, failed);
            }
            logger.warn("Audit batch write failed: type={}, count={}, deferred={}",
                    failure.getClass().getSimpleName(), batch.size(), failed.size());
        }
        synchronized (bufferLock) {
            // In-flight slots remain reserved until failures have rotated to the tail.
            retries.addAll(failed);
            inFlight = 0;
            databaseUnavailable = !available;
            retried.addAndGet(failed.size());
        }
        return available;
    }

    private boolean retryIndividually(List<Log> batch, List<Log> failed) {
        for (int i = 0; i < batch.size(); i++) {
            Log log = batch.get(i);
            try {
                // A previous batch may have committed even if the client received an exception.
                if (!confirmed(log)) logMapper.insert(log);
            } catch (RuntimeException failure) {
                if (unavailable(failure)) {
                    failed.addAll(batch.subList(i, batch.size()));
                    return false;
                }
                // A unique-key error alone cannot prove this record was committed.
                try {
                    if (confirmed(log)) continue;
                } catch (RuntimeException verificationFailure) {
                    if (unavailable(verificationFailure)) {
                        failed.addAll(batch.subList(i, batch.size()));
                        return false;
                    }
                    // Keep an unverifiable row without blocking unrelated records.
                }
                failed.add(log);
            }
        }
        return true;
    }

    private boolean confirmed(Log log) {
        return log.getRequestId() != null && !log.getRequestId().isBlank() && logMapper.containsAudit(log);
    }

    private boolean unavailable(RuntimeException failure) {
        return failure instanceof DataAccessResourceFailureException || failure instanceof TransientDataAccessResourceException;
    }

    @Scheduled(fixedDelay = 5000)
    public void flushPendingLogs() {
        // At most BATCH_SIZE records per tick across both queues.
        flushOne(true);
    }

    @PreDestroy
    public void destroy() {
        if (flushLock.tryLock()) {
            try {
                // Visit the shutdown snapshot once. Never cycle back to failed rows.
                int fresh;
                int deferred;
                synchronized (bufferLock) {
                    fresh = buffer.size();
                    deferred = retries.size();
                }
                if (drain(buffer, fresh)) drain(retries, deferred);
            } finally {
                flushLock.unlock();
            }
        }
        int pending = pendingCount();
        if (pending > 0) {
            logger.error("Audit shutdown with unresolved in-memory records: pending={}, droppedTotal={}", pending, dropped.get());
        }
    }

    private boolean drain(ArrayDeque<Log> source, int count) {
        for (int remaining = count; remaining > 0; remaining -= BATCH_SIZE) {
            if (!flushBatch(source, Math.min(BATCH_SIZE, remaining))) return false;
        }
        return true;
    }
}
