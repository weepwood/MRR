package com.weepwood.imgapi.audit;

import com.weepwood.imgapi.entity.Log;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.atomic.AtomicBoolean;

/** Per-response evidence. Successful writes do not prove receipt or persistence by the client. */
public final class ExportTransferAudit {
    private static final String KEY = ExportTransferAudit.class.getName();
    public enum Count { RECORDED, READ_ONLY, UNCONFIRMED }

    private final String job;
    private final long offset;
    private final long length;
    private final Count count;
    private final AtomicBoolean accessLogged = new AtomicBoolean();
    private final AtomicBoolean disclosureClosed = new AtomicBoolean();
    private volatile boolean asyncFailed;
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

    // A client disconnect may complete the servlet request without another MVC dispatch.
    // Both callbacks can run. Each sink claims its own result before doing any I/O.
    public boolean claimAccessLog() { return accessLogged.compareAndSet(false, true); }
    public boolean claimDisclosure() { return disclosureClosed.compareAndSet(false, true); }

    public void onAsyncCompletion(HttpServletRequest request, Runnable complete) {
        try {
            request.getAsyncContext().addListener(new AsyncListener() {
                @Override public void onComplete(AsyncEvent event) { complete.run(); }
                @Override public void onError(AsyncEvent event) { asyncFailed = true; }
                @Override public void onTimeout(AsyncEvent event) { asyncFailed = true; }
                @Override public void onStartAsync(AsyncEvent event) { event.getAsyncContext().addListener(this); }
            });
        } catch (IllegalStateException ended) {
            // The async cycle already ended. The same claim guards a concurrent MVC callback.
            complete.run();
        }
    }

    public void start() { started = true; }
    public void wrote(int bytes) { written += bytes; }
    public void finish() { finished = true; }
    public boolean complete() { return !asyncFailed && finished && written == length; }

    public void annotate(Log log, boolean failed) {
        String result = !started ? "NOT_STARTED" : !failed && complete() ? "WRITTEN" : "INTERRUPTED";
        log.setAuditAction("EXPORT_TRANSFER");
        log.setAuditTarget(job);
        log.setAuditDescription(result + " offset=" + offset + " length=" + length
                + " written=" + written + " count=" + count);
    }
}
