package com.weepwood.imgapi.service;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Advisory trigger check for the current workbench page. Never authorizes a write. */
final class RepairCompensationPreview {
    private RepairCompensationPreview() {}

    static Map<String, String> read(JdbcTemplate jdbc, List<DataQualityRepairOrderService.Order> orders) {
        var ids = orders.stream().filter(o -> o.censusJobId() == null
                        && ("mr_scan".equals(o.entityType()) || "mr_archive_box_record".equals(o.entityType()))
                        && List.of("PROPOSED", "APPROVED", "APPLIED", "VERIFIED").contains(o.status()))
                .map(DataQualityRepairOrderService.Order::id).toList();
        if (ids.isEmpty()) return Map.of();
        // Reuse the legacy trigger resolver with creation disabled and a bounded set of order IDs.
        String parameters = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        String sql = """
                SELECT o.id, CASE
                    WHEN s.id IS NULL AND b.id IS NULL THEN 'UNKNOWN'
                    WHEN NULLIF(btrim(coalesce(s.sjh, b.sjh)), '') IS NOT NULL THEN 'SHELF'
                    WHEN app.resolve_archive_id(coalesce(s.bah,b.bah),coalesce(s.sjh,b.sjh),false)
                            IS NOT NULL THEN 'RELINK'
                    ELSE 'CONDITIONAL' END AS hint
                FROM app.mrr_data_quality_repair_order o
                LEFT JOIN app.mr_scan s ON o.entity_type='mr_scan' AND s.id=o.scan_id
                LEFT JOIN app.mr_archive_box_record b ON o.entity_type='mr_archive_box_record'
                      AND b.id=CASE WHEN o.entity_type='mr_archive_box_record' THEN o.entity_id::bigint END
                WHERE o.id IN (""" + parameters + ")";
        var hints = new HashMap<String, String>();
        jdbc.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            hints.put(rs.getString("id"), rs.getString("hint"));
        }, ids.toArray());
        return Map.copyOf(hints);
    }
}
