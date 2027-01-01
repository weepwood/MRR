package com.weepwood.imgapi.security;

import com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public record ExternalArchiveGrant(
        String clientId,
        String externalUserId,
        boolean allowDownload,
        long expiresAt,
        List<ExternalArchiveCaseDTO> cases,
        @com.fasterxml.jackson.annotation.JsonIgnore List<Binding> history
) {
    public record Binding(long archiveId, long patientId, String revision, String bah, String sjh) {}

    public ExternalArchiveGrant(String clientId, String externalUserId, boolean allowDownload,
                                long expiresAt, List<ExternalArchiveCaseDTO> cases) {
        this(clientId, externalUserId, allowDownload, expiresAt, cases, List.of());
    }

    /** History additionally binds each pair to the actual foreign key of the current scan. */
    public boolean allows(Scan scan) {
        if (scan == null || !allows(scan.getBah(), scan.getSjh())) return false;
        if (history.isEmpty()) return true;
        String key = keyOf(scan.getBah(), scan.getSjh());
        return scan.getArchiveId() != null && history.stream().anyMatch(item ->
                item.archiveId() == scan.getArchiveId() && key.equals(keyOf(item.bah(), item.sjh())));
    }

    public boolean allows(String bah, String sjh) {
        String key = keyOf(bah, sjh);
        return allowedKeys().contains(key);
    }

    public Set<String> allowedKeys() {
        return cases.stream()
                .map(item -> keyOf(item.getBah(), item.getSjh()))
                .collect(Collectors.toUnmodifiableSet());
    }

    public static String keyOf(String bah, String sjh) {
        return MedicalRecordCodeUtils.normalizeOrEmpty(bah) + ":" + MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
    }
}
