package com.weepwood.imgapi.integration;

import com.weepwood.imgapi.config.IntegrationProperties;
import com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO;
import com.weepwood.imgapi.security.ExternalArchiveGrant;
import com.weepwood.imgapi.service.ScanService;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;

/** Stable source only for isolated audit, logout and candidate-protocol fixtures. */
public final class ExternalScopeFixture {
    private ExternalScopeFixture() {}

    public static IntegrationProperties enabled(String id) {
        var client = new IntegrationProperties.Client();
        client.setClientId(id);
        client.setEnabled(true);
        var props = new IntegrationProperties();
        props.setEnabled(true);
        props.setClients(List.of(client));
        return props;
    }

    public static ScanService stableScans() {
        var scans = mock(ScanService.class);
        when(scans.archiveExportRevision(anyString(),anyString(),eq(List.of()),eq(1))).thenReturn("a".repeat(64));
        return scans;
    }

    public static Map<String,Object> scope(List<ExternalArchiveCaseDTO> cases) {
        return Map.of("version",4,"cases",cases,"sources",cases.stream().map(c -> Map.of(
                "key", ExternalArchiveGrant.keyOf(c.getBah(), c.getSjh()), "count",1,"revision","a".repeat(64))).toList());
    }
}
