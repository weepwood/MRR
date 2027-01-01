package com.weepwood.imgapi.audit;

import com.weepwood.imgapi.entity.Log;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Links an access log to committed events, including both events of a reopened order. */
public final class RepairEventAudit {
    private static final String KEY = RepairEventAudit.class.getName();

    private RepairEventAudit() {}

    public static void linkAfterCommit(long eventId, String action) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
                || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        var request = attributes.getRequest();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                String previous = (String) request.getAttribute(KEY);
                request.setAttribute(KEY, (previous == null ? "" : previous + ", ") + action + " #" + eventId);
            }
        });
    }

    public static void annotate(HttpServletRequest request, Log log) {
        if (request.getAttribute(KEY) instanceof String events) {
            log.setAuditAction("REPAIR_EVENT");
            log.setAuditDescription(events);
        }
    }
}
