package com.zjcxph.imgapi.audit;

import com.zjcxph.imgapi.entity.Log;
import jakarta.servlet.http.HttpServletRequest;

/** Per-response evidence. Successful writes do not prove receipt or persistence by the client. */
public final class ExportTransferAudit {
    private static final String KEY = ExportTransferAudit.class.getName();
    public enum Count { RECORDED, READ_ONLY, UNCONFIRMED }

    private final String job;
    private final long offset;
    private final long length;
    private final Count count;
    private volatile long written;
    private volatile boolean started;
    private volatile boolean finished;

    public ExportTransferAudit(HttpServletRequest request, String job, long offset, long length, Count count) {
        this.job = job;
        this.offset = offset;
        this.length = length;
        this.count = count;
        request.setAttribute(KEY, this);
    }

    public static ExportTransferAudit from(HttpServletRequest request) {
        return (ExportTransferAudit) request.getAttribute(KEY);
    }

    public void start() { started = true; }
    public void wrote(int bytes) { written += bytes; }
    public void finish() { finished = true; }
    public boolean complete() { return finished && written == length; }

    public void annotate(Log log, boolean failed) {
        String result = !started ? "NOT_STARTED" : !failed && complete() ? "WRITTEN" : "INTERRUPTED";
        log.setAuditAction("EXPORT_TRANSFER");
        log.setAuditTarget(job);
        log.setAuditDescription(result + " offset=" + offset + " length=" + length
                + " written=" + written + " count=" + count);
    }
}
