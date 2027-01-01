package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.service.impl.SystemInfoServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("SystemInfoServiceImpl 系统信息服务测试")
class SystemInfoServiceImplTest {

    // SystemInfoServiceImpl 的无参构造器使用 @Value 字段注入，
    // 在单元测试中（无 Spring 容器）会得到默认值，仅验证返回结构
    private final SystemInfoServiceImpl service = new SystemInfoServiceImpl();

    @Test
    void diagnosticsOnlyReturnOperationalFields() {
        var overview = service.getOverview();
        for (var runtime : java.util.List.of(service.getRuntimeInfo(), overview.get("runtime"))) {
            assertThat(((Map<?, ?>) runtime).keySet().stream().map(Object::toString).toList())
                    .containsExactlyInAnyOrder("startTime", "uptimeMillis", "uptimeFormatted");
        }
        for (var info : java.util.List.of(service.getSystemInfo(), overview.get("info"))) {
            var jvm = (Map<?, ?>) ((Map<?, ?>) info).get("jvm");
            assertThat(jvm.containsKey("javaHome")).isFalse();
            assertThat(jvm.get("javaVersion")).isNotNull();
        }
        assertThat(service.getSystemProperties()).containsKey("java.version")
                .doesNotContainKeys("java.home", "user.home", "user.dir", "user.name");
        assertThat(overview.get("properties")).isEqualTo(service.getSystemProperties());
    }

    @Test
    void databaseFailureDoesNotExposeDriverDiagnostics() throws SQLException {
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenThrow(new SQLException("synthetic-driver-detail"));
        ReflectionTestUtils.setField(service, "dataSource", source);
        var components = (Map<?, ?>) service.getHealth().get("components");
        var database = (Map<?, ?>) components.get("database");
        assertThat(database.get("status")).isEqualTo("DOWN");
        assertThat(database.containsKey("error")).isFalse();
        assertThat(service.getOverview().toString().contains("synthetic-driver-detail")).isFalse();
    }

    @Test
    @DisplayName("getSystemInfo — 返回 application/jvm/operatingSystem 三段结构")
    void getSystemInfo_hasExpectedSections() {
        Map<String, Object> info = service.getSystemInfo();

        assertThat(info).containsKeys("application", "jvm", "operatingSystem");

        @SuppressWarnings("unchecked")
        Map<String, String> app = (Map<String, String>) info.get("application");
        assertThat(app).containsKeys("name", "startTime", "runTime");
    }

    @Test
    @DisplayName("getMemoryInfo — 返回 heap/nonHeap/usagePercent")
    void getMemoryInfo_hasExpectedSections() {
        Map<String, Object> mem = service.getMemoryInfo();

        assertThat(mem).containsKeys("heap", "nonHeap", "usagePercent");
        assertThat((String) mem.get("usagePercent")).endsWith("%");
    }

    @Test
    @DisplayName("getRuntimeInfo — 返回运行持续时间")
    void getRuntimeInfo_hasUptime() {
        Map<String, Object> runtime = service.getRuntimeInfo();

        assertThat(runtime).containsKeys("uptimeFormatted", "startTime", "uptimeMillis");
    }

    @Test
    @DisplayName("getHealth — 状态为 UP")
    void getHealth_statusIsUp() {
        Map<String, Object> health = service.getHealth();

        assertThat(health).containsEntry("status", "UP");
        assertThat(health).containsKey("components");
    }

    @Test
    @DisplayName("getGcStats — 包含 totalCollections")
    void getGcStats_hasTotals() {
        Map<String, Object> gc = service.getGcStats();

        assertThat(gc).containsKeys("totalCollections", "totalTimeMs");
        assertThat((Long) gc.get("totalCollections")).isGreaterThanOrEqualTo(0);
    }
}
