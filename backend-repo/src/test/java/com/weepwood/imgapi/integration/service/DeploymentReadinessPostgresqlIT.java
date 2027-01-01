package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.dto.resp.OssBrowserPageDTO;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.SystemSettingService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DeploymentReadinessPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired Flyway flyway;
    @TempDir Path directory;
    private final ImageUrlService source = mock(ImageUrlService.class);
    private DeploymentReadinessService service;

    @BeforeEach
    void setup() {
        var image = new ImageProperties();
        image.setBasePath(directory.toString());
        var export = new ArchiveExportProperties();
        export.setTempDirectory(directory.toString());
        var oss = mock(OssService.class);
        when(oss.browseObjects("medical-records/", null, 1)).thenReturn(new OssBrowserPageDTO());
        when(source.isGatewayDelivery()).thenReturn(true);
        when(source.getEffectiveImageSource()).thenReturn("local");
        service = new DeploymentReadinessService(jdbc, flyway, image, export, source, oss,
                mock(SystemSettingService.class), 0L, 48L, 2L, 1_000_000L);
    }

    @AfterEach
    void close() {
        service.shutdown();
    }

    private Map<?, ?> check(String code) {
        var checks = (List<?>) service.getSnapshot().get("checks");
        return checks.stream().map(item -> (Map<?, ?>) item)
                .filter(item -> code.equals(item.get("code"))).findFirst().orElseThrow();
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "oss"})
    void switchingPreferredSourceDoesNotMixDifferentChecksWithinOneRefresh(String first) {
        String next = first.equals("oss") ? "local" : "oss";
        when(source.getEffectiveImageSource()).thenReturn(first, next);
        for (String preferred : List.of(first, next)) {
            var snapshot = service.refreshSnapshot();
            boolean remote = preferred.equals("oss");
            assertThat(snapshot.get("readOnly")).isEqualTo(remote);
            assertThat(snapshot.get("ready")).isEqualTo(!remote);
            assertThat(service.isReadOnly()).isEqualTo(remote);
            assertThat(check("oss").get("severity")).isEqualTo(remote ? "CRITICAL" : "WARNING");
            assertThat(check("oss").get("passed")).isEqualTo(!remote);
            assertThat(check(remote ? "nginx-images" : "local-images").get("severity"))
                    .isEqualTo(remote ? "WARNING" : "CRITICAL");
        }
        verify(source, times(2)).getEffectiveImageSource();
    }

    private void validateInTestTransaction() {
        jdbc.execute("ALTER TABLE app.mr_statistics VALIDATE CONSTRAINT fk_mr_statistics_archive");
        jdbc.execute("ALTER TABLE app.mr_scan VALIDATE CONSTRAINT fk_mr_scan_archive");
        jdbc.execute("ALTER TABLE app.mr_archive_box_record VALIDATE CONSTRAINT fk_archive_box_record_archive");
    }

    private void assertForeignKeys(int found, int unvalidated) {
        service.refreshSnapshot();
        var result = check("archive-foreign-keys");
        assertThat(result.get("severity")).isEqualTo("WARNING");
        assertThat(result.get("passed")).isEqualTo(found == 3 && unvalidated == 0);
        assertThat(result.get("details")).isEqualTo(Map.of("expected", 3, "found", found, "notValidated", (long) unvalidated));
        assertThat(service.isReadOnly()).isFalse();
    }

    @Test
    void unrelatedSameNameNeitherInvalidatesNorReplacesAnArchiveConstraint() {
        validateInTestTransaction();
        assertForeignKeys(3, 0);
        jdbc.execute("CREATE TEMP TABLE unrelated (id integer CONSTRAINT fk_mr_scan_archive CHECK (id > 0)) ON COMMIT DROP");
        assertForeignKeys(3, 0);
        jdbc.execute("ALTER TABLE app.mr_scan RENAME CONSTRAINT fk_mr_scan_archive TO original_scan_fk");
        assertForeignKeys(2, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"check", "column", "target", "delete", "pending"})
    void archiveForeignKeyMustMatchTheMigratedRelationship(String variant) {
        validateInTestTransaction();
        jdbc.execute("ALTER TABLE app.mr_scan RENAME CONSTRAINT fk_mr_scan_archive TO original_scan_fk");
        var definition = switch (variant) {
            case "check" -> "CHECK (id > 0)";
            case "column" -> "FOREIGN KEY (id) REFERENCES app.mr_archive(id) ON DELETE SET NULL NOT VALID";
            case "target" -> "FOREIGN KEY (archive_id) REFERENCES app.mr_scan(id) ON DELETE SET NULL NOT VALID";
            case "delete" -> "FOREIGN KEY (archive_id) REFERENCES app.mr_archive(id) ON DELETE RESTRICT NOT VALID";
            case "pending" -> "FOREIGN KEY (archive_id) REFERENCES app.mr_archive(id) ON DELETE SET NULL NOT VALID";
            default -> throw new AssertionError(variant);
        };
        jdbc.execute("ALTER TABLE app.mr_scan ADD CONSTRAINT fk_mr_scan_archive " + definition);
        if ("pending".equals(variant)) {
            assertForeignKeys(3, 1);
            jdbc.execute("ALTER TABLE app.mr_scan VALIDATE CONSTRAINT fk_mr_scan_archive");
            assertForeignKeys(3, 0);
        } else {
            assertForeignKeys(2, 0);
        }
    }
}
