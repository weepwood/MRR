package com.weepwood.imgapi.unit.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("上传大小限制配置测试")
class MultipartConfigurationTest {

    @Test
    @DisplayName("默认上传限制覆盖业务导入的最大 50 MB 上限")
    void multipartLimitsCoverBusinessImportMaximum() throws IOException {
        Properties properties = loadMainResource("application.properties");

        DataSize maxFileSize = DataSize.parse(
                properties.getProperty("spring.servlet.multipart.max-file-size"));
        DataSize maxRequestSize = DataSize.parse(
                properties.getProperty("spring.servlet.multipart.max-request-size"));

        // 统计/扫描导入业务上限为 50 MB；未配置时 Spring Boot 默认仅 1 MB。
        assertThat(maxFileSize.toMegabytes()).isGreaterThanOrEqualTo(50);
        assertThat(maxRequestSize.toBytes()).isGreaterThan(maxFileSize.toBytes());
    }

    private Properties loadMainResource(String fileName) throws IOException {
        Path path = Path.of("src", "main", "resources", fileName);
        assertThat(path).as("主配置资源 %s 应存在", path).exists();
        try (InputStream input = Files.newInputStream(path)) {
            Properties properties = new Properties();
            properties.load(input);
            return properties;
        }
    }
}
