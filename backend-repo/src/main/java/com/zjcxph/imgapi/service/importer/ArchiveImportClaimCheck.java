package com.zjcxph.imgapi.service.importer;

import com.zjcxph.imgapi.utils.MedicalRecordCodeUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Detects conflicting identity claims inside one parsed import file, before staging.
 * This is not a database resolver, source authority check, or permission decision.
 */
public final class ArchiveImportClaimCheck {
    private ArchiveImportClaimCheck() {}

    public record Claim(int sourceRow, String bah, String sjh) {}

    private static final class Group {
        private String bahKey;
        private String rawSelector;
        private String effectiveShelf;
        private boolean seen;
        private boolean conflict;
        private boolean aliases;

        void observe(String bah, String raw, String effective) {
            if (!bah.isEmpty()) {
                if (bahKey != null && !bahKey.equals(bah)) conflict = true;
                if (bahKey == null) bahKey = bah;
            }
            if (seen) {
                if (!Objects.equals(rawSelector, raw)) aliases = true;
                if (!Objects.equals(effectiveShelf, effective)) conflict = true;
            } else {
                rawSelector = raw;
                effectiveShelf = effective;
                seen = true;
            }
        }
    }

    private record Keys(String bah, String shelf, boolean low) {}

    private static Keys keys(Claim claim) {
        String bah = MedicalRecordCodeUtils.toSearchTerm(claim.bah());
        boolean low = bah.matches("[1-9][0-9]{0,6}");
        String shelf = MedicalRecordCodeUtils.toSearchTerm(claim.sjh());
        if (shelf.isEmpty() && low) shelf = bah;
        return new Keys(bah, shelf, low);
    }

    public static void validate(List<Claim> claims, DataExchangeImportSupport.ErrorCollector errors) {
        Map<String, Group> shelves = new HashMap<>();
        Map<String, Group> lowBahs = new HashMap<>();
        for (Claim claim : claims) {
            Keys key = keys(claim);
            String selector = claim.sjh() == null ? "BAH:" + claim.bah() : "SJH:" + claim.sjh();
            if (!key.shelf().isEmpty()) {
                shelves.computeIfAbsent(key.shelf(), ignored -> new Group())
                        .observe(key.bah(), selector, key.shelf());
            }
            if (key.low()) {
                lowBahs.computeIfAbsent(key.bah(), ignored -> new Group())
                        .observe(key.bah(), selector, key.shelf());
            }
        }
        // Report every affected row, including exact duplicate file rows.
        // Do not log or echo raw medical identifiers.
        for (Claim claim : claims) {
            Keys key = keys(claim);
            Group shelf = shelves.get(key.shelf());
            Group low = key.low() ? lowBahs.get(key.bah()) : null;
            if (shelf != null && shelf.conflict) {
                errors.add(claim.sourceRow(), "bah/sjh", "文件内同一上架号对应多个不同病案号，请核实来源", "");
            } else if (low != null && low.conflict) {
                errors.add(claim.sourceRow(), "bah/sjh", "文件内同一低位病案号对应多个上架号，请核实来源", "");
            } else if (shelf != null && shelf.aliases) {
                errors.add(claim.sourceRow(), "sjh", "文件内同一身份存在不同原始查询编号，请核实后统一提交", "");
            }
        }
    }
}
