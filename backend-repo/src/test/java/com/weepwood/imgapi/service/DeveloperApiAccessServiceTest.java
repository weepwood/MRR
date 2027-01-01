package com.weepwood.imgapi.service;

import com.weepwood.imgapi.entity.SystemSetting;
import com.weepwood.imgapi.mapper.SystemSettingMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeveloperApiAccessServiceTest {

    @Mock private SystemSettingMapper systemSettingMapper;
    @Mock private DeveloperModeService developerModeService;

    @Test
    void waitingReaderHonorsConcurrentDisableAndNeverReloadsStaleSetting() throws Exception {
        var service = new DeveloperApiAccessService(systemSettingMapper, developerModeService);
        service.refreshFromValue("true");
        service.invalidate();
        var result = new FutureTask<>(service::isEnabled);
        var threads = ManagementFactory.getThreadMXBean();
        long owner = Thread.currentThread().threadId();
        synchronized (service) {
            var reader = Thread.ofPlatform().daemon().start(result);
            // Wait for the cache miss to reach the service monitor before disabling access.
            await().pollInterval(Duration.ofMillis(5)).atMost(Duration.ofSeconds(5)).until(() -> {
                var state = threads.getThreadInfo(reader.threadId());
                return state != null && state.getThreadState() == Thread.State.BLOCKED
                        && state.getLockOwnerId() == owner;
            });
            service.refreshFromValue("  ");
        }
        assertThat(result.get(5, TimeUnit.SECONDS)).isFalse();
        verify(systemSettingMapper, never()).findByKey(DeveloperApiAccessService.SETTING_KEY);
        verify(developerModeService, never()).isEnabled();
    }

    @Test
    void shouldRequireBothDeveloperModeAndApiSwitch() {
        DeveloperApiAccessService service = new DeveloperApiAccessService(systemSettingMapper, developerModeService);
        service.refreshFromValue("true");
        when(developerModeService.isEnabled()).thenReturn(false);

        assertThat(service.isEnabled()).isFalse();
    }

    @Test
    void shouldAllowApiPermissionBypassFromTrustedDeveloperSource() {
        DeveloperApiAccessService service = new DeveloperApiAccessService(systemSettingMapper, developerModeService);
        service.refreshFromValue("true");
        when(developerModeService.isEnabled()).thenReturn(true);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/oss/migration/jobs");
        when(developerModeService.isArchiveLegacyRequestAvailable(request)).thenReturn(true);

        assertThat(service.isPermissionBypassAllowed(request)).isTrue();
    }

    @Test
    void authorizationHeaderDoesNotReplaceLoginValidationInThisService() {
        DeveloperApiAccessService service = new DeveloperApiAccessService(systemSettingMapper, developerModeService);
        service.refreshFromValue("true");
        when(developerModeService.isEnabled()).thenReturn(true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/settings");
        request.addHeader("Authorization", "Bearer real-token-validated-by-login-interceptor");
        when(developerModeService.isArchiveLegacyRequestAvailable(request)).thenReturn(true);

        assertThat(service.isPermissionBypassAllowed(request)).isTrue();
    }

    @Test
    void shouldRejectNonApiRequestBeforeSourceCheck() {
        DeveloperApiAccessService service = new DeveloperApiAccessService(systemSettingMapper, developerModeService);
        service.refreshFromValue("true");
        when(developerModeService.isEnabled()).thenReturn(true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/assets/app.js");

        assertThat(service.isPermissionBypassAllowed(request)).isFalse();
        verify(developerModeService, never()).isArchiveLegacyRequestAvailable(request);
    }

    @Test
    void shouldFailClosedWhenApiSettingCannotBeRead() {
        when(systemSettingMapper.findByKey(DeveloperApiAccessService.SETTING_KEY))
                .thenThrow(new IllegalStateException("database unavailable"));
        DeveloperApiAccessService service = new DeveloperApiAccessService(systemSettingMapper, developerModeService);

        assertThat(service.isEnabled()).isFalse();
    }

    @Test
    void shouldLoadEnabledSettingFromDatabase() {
        when(systemSettingMapper.findByKey(DeveloperApiAccessService.SETTING_KEY))
                .thenReturn(new SystemSetting(DeveloperApiAccessService.SETTING_KEY, "true", null));
        when(developerModeService.isEnabled()).thenReturn(true);
        DeveloperApiAccessService service = new DeveloperApiAccessService(systemSettingMapper, developerModeService);

        assertThat(service.isEnabled()).isTrue();
    }
}
