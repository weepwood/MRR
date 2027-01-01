package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.config.IntegrationProperties;
import com.weepwood.imgapi.dto.resp.ExternalArchiveIntegrationStatusResponse;
import com.weepwood.imgapi.utils.IpUtil;
import com.weepwood.imgapi.utils.SecretPolicy;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 只面向 MRR 管理员的外部影像集成诊断接口。
 *
 * <p>该接口用于告诉认证测试台“是否启用、客户端是否配置、当前来源 IP 是否允许”，
 * 不返回或校验 HMAC Secret 明文。</p>
 */
@RestController
@RequestMapping("/api/v1/integration/archive")
public class ExternalArchiveIntegrationStatusController {

    private final IntegrationProperties properties;

    public ExternalArchiveIntegrationStatusController(IntegrationProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/status")
    @RequirePermissions({"user:manage"})
    public Result<ExternalArchiveIntegrationStatusResponse> status(HttpServletRequest request) {
        String requestIp = IpUtil.getClientIp(request);
        List<ExternalArchiveIntegrationStatusResponse.ClientStatus> clients = safeClients().stream()
                .filter(client -> client != null)
                .map(client -> new ExternalArchiveIntegrationStatusResponse.ClientStatus(
                        StringUtils.hasText(client.getClientId()) ? client.getClientId().trim() : "",
                        client.isEnabled(),
                        StringUtils.hasText(client.getSecret()) && !SecretPolicy.isPlaceholder(client.getSecret()),
                        safeAllowedIps(client),
                        isIpAllowed(client, requestIp),
                        client.isHistoryEnabled()
                ))
                .toList();

        return Result.success(new ExternalArchiveIntegrationStatusResponse(
                properties.isEnabled(),
                requestIp,
                properties.getTicketTtlSeconds(),
                properties.getSessionTtlSeconds(),
                properties.getTimestampToleranceSeconds(),
                properties.getMaxArchivesPerTicket(),
                clients
        ));
    }

    private List<IntegrationProperties.Client> safeClients() {
        return properties.getClients() == null ? List.of() : properties.getClients();
    }

    private List<String> safeAllowedIps(IntegrationProperties.Client client) {
        return client.getAllowedIps() == null
                ? List.of()
                : client.getAllowedIps().stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    private boolean isIpAllowed(IntegrationProperties.Client client, String requestIp) {
        List<String> allowedIps = safeAllowedIps(client);
        if (allowedIps.isEmpty()) {
            // 与 ExternalArchiveAccessService 的 fail-closed 语义保持一致：未配置白名单即拒绝。
            return false;
        }
        return allowedIps.stream().anyMatch(value -> "*".equals(value) || value.equals(requestIp));
    }
}
