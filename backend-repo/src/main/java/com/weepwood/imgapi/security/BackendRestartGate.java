package com.weepwood.imgapi.security;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Single-instance admission fence for planned restart. Never interrupt an admitted write. */
@Component
public class BackendRestartGate extends OncePerRequestFilter {
    public static final String PATH = "/api/v1/system/backend-restart";
    private int writes;
    private boolean restarting;

    synchronized boolean admit() {
        if (restarting) return false;
        writes++;
        return true;
    }
    synchronized void release() { writes--; }
    public synchronized boolean begin() {
        if (restarting || writes != 0) return false;
        restarting = true;
        return true;
    }
    public synchronized void abort() { restarting = false; }
    public synchronized boolean isRestarting() { return restarting; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        String method = request.getMethod();
        if (!path.startsWith("/api/") || "GET".equals(method) || "HEAD".equals(method)
                || "OPTIONS".equals(method) || ("POST".equals(method) && PATH.equals(path))) {
            chain.doFilter(request, response);
            return;
        }
        if (!admit()) {
            response.setStatus(503);
            response.setContentType("application/json;charset=UTF-8");
            response.setHeader("Retry-After", "30");
            response.getWriter().write("{\"code\":503,\"message\":\"后端服务正在准备重启，请稍后重试\"}");
            return;
        }
        AtomicBoolean released = new AtomicBoolean();
        Runnable finish = () -> { if (released.compareAndSet(false, true)) release(); };
        try { chain.doFilter(request, response); }
        finally {
            if (request.isAsyncStarted()) {
                try {
                    request.getAsyncContext().addListener(new AsyncListener() {
                        public void onComplete(AsyncEvent event) { finish.run(); }
                        public void onError(AsyncEvent event) { }
                        public void onTimeout(AsyncEvent event) { }
                        public void onStartAsync(AsyncEvent event) { event.getAsyncContext().addListener(this); }
                    });
                } catch (IllegalStateException completed) { finish.run(); }
            } else finish.run();
        }
    }
}
