package com.weepwood.imgapi.config;

import com.weepwood.imgapi.service.DatabaseCheckService;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.stereotype.Component;

import java.util.Map;

/** The local manager needs a fresh phase, never a report, user, or batch identifier. */
@Component
public class DatabaseCheckInfo implements InfoContributor {
    private final DatabaseCheckService checks;

    public DatabaseCheckInfo(DatabaseCheckService checks) {
        this.checks = checks;
    }

    @Override
    public void contribute(Info.Builder builder) {
        builder.withDetail("databaseCheck", Map.of("phase", checks.drainState(), "sampledAt", System.currentTimeMillis()));
    }
}
