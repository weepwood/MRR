package com.weepwood.imgapi.service;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Only closed vocabularies and non-negative counts can reach the workbench or CSV. */
public final class DatabaseCheckReport {
    public record Finding(String source, String scope, String item, String detail, long count) {}
    public record Guard(String item, String result) {}
    public record Observation(String source, String scope, String state, String reason, long count) {}
    private static final Map<String,String> TABLES = Map.of(
            "mr_archive","主档", "mr_patient","住院", "mr_scan","扫描",
            "mr_statistics","统计", "mr_archive_box_record","装箱");
    private static final Map<String,String> REQUIREMENTS = Map.ofEntries(
            Map.entry("postgresql_16","数据库版本"), Map.entry("read_only","只读事务"),
            Map.entry("runtime_role","应用账号权限"), Map.entry("shelf_ledger","上架台账"),
            Map.entry("app.numeric_code_key(text)","编号归一规则"),
            Map.entry("app.archive_identity_key_v1(text,text)","住院编号规则"),
            Map.entry("app.resolve_archive_identity_v1(text,text)","主档匹配规则"),
            Map.entry("app.archive_patient_reconciliation_v1(bigint,bigint,integer)","患者对账"),
            Map.entry("app.archive_source_reconciliation_v1(text,bigint,bigint,integer)","来源对账"),
            Map.entry("app.archive_identity_census_v1(bigint,bigint,integer)","主档普查"),
            Map.entry("trigger.trg_mr_scan_resolve_archive","扫描触发器"),
            Map.entry("trigger.trg_mr_statistics_sync_archive","统计触发器"),
            Map.entry("trigger.trg_archive_box_resolve_archive","装箱触发器"),
            Map.entry("trigger.trg_mrr_archive_guard_insert","主档防重建"),
            Map.entry("trigger.trg_mrr_archive_guard_update","主档编号保护"),
            Map.entry("trigger.mr_scan.zz_mrr_archive_link","扫描归属保护"),
            Map.entry("trigger.mr_statistics.zz_mrr_archive_link","统计归属保护"),
            Map.entry("trigger.mr_archive_box_record.zz_mrr_archive_link","装箱归属保护"),
            Map.entry("patient_unique_archive_id","患者关联唯一约束"));
    private static final Map<String,String> RESULTS = Map.of(
            "OK","通过", "STOP","未通过", "REVIEW_HISTORY","历史行待验证",
            "REVIEW_MISSING","缺少外键", "REVIEW_TRIGGERS","触发器待核",
            "REVIEW_UNIQUENESS","唯一约束待核", "REVIEW_ROLE","应用账号权限较高");
    private static final Map<String,String> LINKS = Map.of(
            "TOTAL","总行数", "MASTER_UNIQUE","主档编号唯一", "MASTER_REVIEW","主档待核",
            "UNLINKED","未关联", "ORPHAN","引用失效", "LINKED_MATCH","编号吻合",
            "LINKED_WRONG_TARGET","关联目标不符", "LINKED_CODE_CONFLICT","关联编号冲突",
            "LINKED_UNVERIFIED","已关联待核");
    private static final Map<String,String> REASONS = Map.of(
            "ALL","合计", "UNIQUE_MATCH","唯一编号匹配", "SHELF_ONLY_CANDIDATE","仅上架号候选",
            "AMBIGUOUS","多个候选", "CODE_CONFLICT","编号冲突", "NO_MATCH","无候选",
            "INVALID_CODE","无效编号", "IDENTITY_INSUFFICIENT","编号不全");
    private record Cross(String source,String scope,String label) {}
    private static final Map<String,Cross> CROSS = Map.of(
            "PATIENT_SHELF_ID_CONFLICT", new Cross("证件","上架号组","同一上架号不同证件"),
            "DOCUMENT_MISSING", new Cross("证件","住院行","缺少证件"),
            "DOCUMENT_FORMAT", new Cross("证件","住院行","证件格式待核"),
            "MULTIPLE_PATIENT_LINKS", new Cross("住院","主档组","同一主档多条登记"),
            "NO_ACTIVE_SCAN", new Cross("统计","统计行","已挂主档无有效扫描"));
    private static final Map<String,Set<String>> SCOPES = Map.of(
            "扫描", Set.of("有效","失效","状态未知"), "装箱", Set.of("正常","其他状态"));
    private DatabaseCheckReport() {}

    static final class Incomplete extends IllegalStateException {
        Incomplete() { super("数据库检查核对失败"); }
    }

    private static void require(boolean valid) {
        if (!valid) throw new Incomplete();
    }

    public static List<Guard> guards(Map<String,String> rows) {
        var expected = new TreeMap<>(REQUIREMENTS);
        TABLES.forEach((key, label) -> {
            expected.put(key, label + "表");
            if (!key.equals("mr_archive")) expected.put("fk." + key, label + "外键");
        });
        require(expected.keySet().equals(rows.keySet()));
        var guards = new ArrayList<Guard>();
        expected.forEach((key, label) -> {
            String status = RESULTS.get(rows.get(key));
            require(status != null);
            guards.add(new Guard(label, status));
        });
        guards.sort(Comparator.comparing(g -> "通过".equals(g.result())));
        return List.copyOf(guards);
    }

    public static List<Finding> validate(List<Observation> rows) {
        var totals = new HashMap<String,Long>();
        var sums = new HashMap<String,Long>();
        var extras = new HashSet<String>();
        var keys = new HashSet<List<String>>();
        var report = new ArrayList<Finding>();
        for (var row : rows) {
            var source = row.source();
            var state = row.state();
            var reason = row.reason();
            var scope = row.scope();
            long n = row.count();
            require(source != null && scope != null && state != null && reason != null);
            require(n >= 0 && keys.add(List.of(source,scope,state,reason)));
            if ("CROSS_CHECK".equals(state)) {
                var cross = CROSS.get(reason);
                require(cross != null && cross.source().equals(source) && cross.scope().equals(scope)
                        && extras.add(reason));
                report.add(new Finding(source,scope,"交叉检查",cross.label(),n));
                continue;
            }
            require(TABLES.containsValue(source) && LINKS.containsKey(state) && REASONS.containsKey(reason));
            if ("TOTAL".equals(state)) {
                require("全部".equals(scope) && "ALL".equals(reason));
                totals.put(source,n);
            } else {
                require(!"ALL".equals(reason) && SCOPES.getOrDefault(source,Set.of("全部")).contains(scope));
                require(state.startsWith("MASTER_") == "主档".equals(source));
                sums.merge(source,n,Math::addExact);
            }
            report.add(new Finding(source,scope,LINKS.get(state),REASONS.get(reason),n));
        }
        require(totals.size() == TABLES.size() && extras.equals(CROSS.keySet()));
        totals.forEach((key,total) -> require(total.equals(sums.getOrDefault(key,0L))));
        return List.copyOf(report);
    }

    static byte[] csv(List<Guard> guards, List<Finding> findings) {
        var hideTotals = new HashSet<String>();
        for (var row : findings) {
            // Document checks are patient-derived. There is no separate document TOTAL row.
            if (row.count() > 0 && row.count() < 5) {
                hideTotals.add("证件".equals(row.source()) ? "住院" : row.source());
            }
        }
        var csv = new StringBuilder("\uFEFF类别,范围,检查项,结果或原因,数量\r\n");
        for (var guard : guards) {
            csv.append("预检,数据库,").append(guard.item()).append(',').append(guard.result()).append(",\r\n");
        }
        for (var row : findings) {
            String count = "总行数".equals(row.item()) && hideTotals.contains(row.source()) ? "已隐藏"
                    : row.count() > 0 && row.count() < 5 ? "不足5" : Long.toString(row.count());
            csv.append(String.join(",",row.source(),row.scope(),row.item(),row.detail(),count)).append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }
}
