package com.weepwood.imgapi.service;

import com.weepwood.imgapi.security.PublishedSeedCredentials;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class PublishedSeedCredentialsTest {
    @Test
    void recognizesEveryHistoricalSeedWithoutRejectingNewBcrypt() throws Exception {
        String migration;
        try (var input = getClass().getResourceAsStream("/db/migration/V20260719174500__force_seed_account_password_change.sql")) {
            if (input == null) throw new IllegalStateException("Missing seed migration");
            migration = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        var found = Pattern.compile("username = '[^']+' AND password_hash = '([^']+)'").matcher(migration);
        int count = 0;
        while (found.find()) {
            assertThat(PublishedSeedCredentials.isPublishedSeed(found.group(1))).isTrue();
            count++;
        }
        assertThat(count).isEqualTo(4);
        assertThat(PublishedSeedCredentials.isPublishedSeed(PasswordUtil.encode("synthetic-new-password"))).isFalse();
        assertThat(PublishedSeedCredentials.isPublishedSeed(null)).isFalse();
    }
}
