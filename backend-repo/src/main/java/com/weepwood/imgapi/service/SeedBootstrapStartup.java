package com.weepwood.imgapi.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

@Component
public class SeedBootstrapStartup {
    private final SeedBootstrapService bootstrap;
    private final String file;

    public SeedBootstrapStartup(SeedBootstrapService bootstrap,
                                @Value("${mrr.bootstrap.admin-secret-file:}") String file) {
        this.bootstrap = bootstrap;
        this.file = file;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initialize() {
        if (!file.isBlank()) bootstrap.bootstrap(Path.of(file));
    }
}
