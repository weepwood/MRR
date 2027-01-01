package com.weepwood.imgapi.service;

import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

import java.time.LocalDateTime;
import java.util.concurrent.LinkedBlockingQueue;

/** Single-process exit evidence. A restart uses the existing startup snapshot instead. */
final class ArchiveExportExitRecovery {
    private static final Logger log = LoggerFactory.getLogger(ArchiveExportExitRecovery.class);
    private record Exit(String id, LocalDateTime expiry) {}
    private final LinkedBlockingQueue<Exit> pending = new LinkedBlockingQueue<>();

    // Pause new claims during an extended outage. At most the already running workers
    // can add to this backlog. Unclaimed rows remain PENDING for the normal sweep.
    boolean saturated() {
        return pending.size() >= 200;
    }

    void defer(String id, LocalDateTime expiry) {
        pending.add(new Exit(id, expiry));
        log.warn("Export worker exited with unconfirmed state, queued for reconciliation");
    }

    // Called only from the existing serialized polling loop. Rotate failures to avoid starving unrelated claims.
    void reconcile(ArchiveExportJobRepository repository, ArchiveExportTempFileManager files) {
        // 每轮每个退出记录只处理一次，未确认的轮转到下次，避免持续重试同一行。
        int limit = Math.min(200, pending.size());
        for (int i = 0; i < limit; i++) {
            var exit = pending.peek();
            if (exit == null) return;
            try {
                repository.settleExitedClaim(exit.id(), exit.expiry());
                var row = repository.findById(exit.id()).orElse(null);
                if (row != null && exit.expiry().equals(row.getExpiresAt())) {
                    if ("PROCESSING".equals(row.getStatus())) {
                        pending.add(pending.remove());
                        continue;
                    }
                    if (("FAILED".equals(row.getStatus()) || "CANCELLED".equals(row.getStatus()))
                            && row.getFilePath() != null) {
                        files.deleteManagedFile(row.getFilePath());
                    }
                }
                pending.remove();
            } catch (DataAccessException outage) {
                pending.add(pending.remove());
                log.warn("Export exit reconciliation deferred because database is unavailable");
                return;
            }
        }
    }
}
