package com.weepwood.imgapi.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** Shared internal source vocabulary, not an API request or authorization contract. */
public final class ArchiveIdentitySource {
    private ArchiveIdentitySource() {}

    public enum SourceKind { STATISTICS, SCAN, BOX, PATIENT }

    public record SourceSnapshot(SourceKind kind, @JsonIgnore long sourceId,
                                 @JsonIgnore String bah, @JsonIgnore String sjh,
                                 @JsonIgnore Long linkedArchiveId, @JsonIgnore String sourceFingerprint) {
        @Override public String toString() { return "ArchiveSourceSnapshot[redacted]"; }
    }

    public static boolean validId(SourceKind kind, long id) {
        return kind != null && id > 0 && (kind == SourceKind.BOX || id <= Integer.MAX_VALUE);
    }
}
