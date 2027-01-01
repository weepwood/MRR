package com.weepwood.imgapi.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** No shell, no request arguments, no automatic privilege elevation. */
@Component
public class BackendRestartLauncher {
    private final boolean enabled;
    public BackendRestartLauncher(@Value("${mrr.backend.restart.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }
    public boolean available() {
        return enabled && System.getProperty("os.name", "").startsWith("Windows");
    }
    private Process start(String operation) throws IOException {
        if (!available()) throw new IOException("Restart unavailable");
        String root = System.getenv("SystemRoot");
        if (root == null || root.isBlank()) throw new IOException("Windows root unavailable");
        return new ProcessBuilder(Path.of(root, "System32", "schtasks.exe").toString(),
                operation, "/TN", "MRR-Backend-Restart")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }
    public boolean provisioned() {
        try {
            Process process = start("/Query");
            if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); return false; }
            return process.exitValue() == 0;
        } catch (IOException ex) { return false; }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); return false; }
    }
    public enum Outcome { ACCEPTED, NOT_STARTED, UNKNOWN }
    public Outcome request() {
        Process process;
        try { process = start("/Run"); }
        catch (IOException ex) { return Outcome.NOT_STARTED; }
        try {
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return Outcome.UNKNOWN;
            }
            return process.exitValue() == 0 ? Outcome.ACCEPTED : Outcome.UNKNOWN;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Outcome.UNKNOWN;
        }
    }
}
