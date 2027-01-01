package com.weepwood.imgapi.common;

import com.weepwood.imgapi.utils.AuthContext;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Capture the verified request before MVC hands a stream to a different thread. */
public final class ArchiveDelivery {
    private static final String CHECK = ArchiveDelivery.class.getName();
    private static final int WINDOW = 1024 * 1024;
    private ArchiveDelivery() {}

    @FunctionalInterface
    public interface Check extends Consumer<String> {}

    public static void bind(HttpServletRequest request, Check check) {
        request.setAttribute(CHECK, check);
    }

    public static Runnable capture(String permission) {
        return capture(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                ? attrs.getRequest() : null, permission);
    }

    public static Runnable capture(HttpServletRequest request, String permission) {
        if (request != null && request.getAttribute(CHECK) instanceof Check check) {
            return () -> check.accept(permission);
        }
        if (AuthContext.getCurrentTokenHash() != null) {
            throw new IllegalStateException("Missing verified archive delivery context");
        }
        // No login binding for the explicitly configured compatibility mode or direct calls.
        return () -> {};
    }

    /** First write, then every MiB or one second, including after a slow source read.
     * A failed check is sticky: a ZIP writer closing in finally must not emit a trailer. */
    public static OutputStream checked(OutputStream target, Runnable check) {
        Objects.requireNonNull(check);
        return new OutputStream() {
            private long deadline;
            private int remaining;
            private boolean denied;

            private void renew() throws IOException {
                if (denied) throw new IOException("Archive delivery stopped");
                if (remaining > 0 && System.nanoTime() - deadline < 0) return;
                denied = true;
                try {
                    check.run();
                } catch (RuntimeException failure) {
                    throw new IOException("Archive delivery authorization unavailable", failure);
                }
                remaining = WINDOW;
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                denied = false;
            }

            @Override public void write(int value) throws IOException {
                renew();
                target.write(value);
                remaining--;
            }

            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                Objects.checkFromIndexSize(offset, length, bytes.length);
                while (length > 0) {
                    renew();
                    int count = Math.min(remaining, length);
                    target.write(bytes, offset, count);
                    remaining -= count;
                    offset += count;
                    length -= count;
                }
            }

            @Override public void flush() throws IOException {
                if (!denied) target.flush();
            }
        };
    }
}
