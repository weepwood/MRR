package com.weepwood.imgapi.audit;

import com.weepwood.imgapi.common.Permissions;
import com.weepwood.imgapi.dto.resp.UserOperationReport.Change;
import com.weepwood.imgapi.entity.ArchiveBoxRecord;
import com.weepwood.imgapi.entity.AuthRole;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.utils.ArchiveBoxStatus;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.*;
import java.util.stream.Collectors;

/** Only bounded, non-identifying tokens cross the transaction boundary. */
public final class OperationChanges {
    private static final String KEY = OperationChanges.class.getName();
    private static final String PREFIX = "DIFF1|";
    private static final Map<String,String> LABELS = Map.ofEntries(
            Map.entry("BAH","病案号"), Map.entry("SJH","上架号"), Map.entry("NAME","姓名"),
            Map.entry("CARD","证件号"), Map.entry("DATE","入院日期"), Map.entry("TIME","入院时间"),
            Map.entry("DEPT","科室"), Map.entry("WARD","病区"), Map.entry("BED","床位"),
            Map.entry("BOX_NO","实际箱号"), Map.entry("EXPECTED","预计箱号"), Map.entry("REMARK","备注"),
            Map.entry("BOX_STATUS","装箱状态"), Map.entry("DISPLAY","显示名称"), Map.entry("ROLE","账号角色"),
            Map.entry("ACCOUNT","账号状态"), Map.entry("ROLE_NAME","角色名称"),
            Map.entry("DESC","角色说明"), Map.entry("SORT","排序"), Map.entry("GRANTS","其他授权"));
    private static final Map<String,String> VALUES = Map.ofEntries(
            Map.entry("EMPTY","未填写"), Map.entry("SET","已填写（脱敏）"), Map.entry("OTHER_ROLE","其他角色"),
            Map.entry("NORMAL","正常"), Map.entry("MISSING","缺失"), Map.entry("MISPLACED","位置不一致"),
            Map.entry("CONFLICT","箱号冲突"), Map.entry("OTHER","其他异常"), Map.entry("UNKNOWN","未知"),
            Map.entry("active","启用"), Map.entry("disabled","停用"), Map.entry("pending","待审"),
            Map.entry("rejected","已拒绝"), Map.entry("ADMIN","管理员"), Map.entry("READER","只读"),
            Map.entry("DOCTOR","医生"), Map.entry("AUDITOR","审计员"), Map.entry("OPERATOR","操作员"),
            Map.entry("YES","有权限"), Map.entry("NO","无权限"));
    private static final Set<String> ROLES = Set.of("ADMIN","DOCTOR","READER","AUDITOR","OPERATOR");
    private static final Map<String,String> GRANTS = Permissions.ALL_PERMISSIONS.stream()
            .collect(Collectors.toUnmodifiableMap(OperationChanges::permissionToken, p -> p));
    private static String permissionToken(String value) {
        return "P_" + value.replace(':','_').replace('-','_').toUpperCase(Locale.ROOT);
    }

    // SQL and Java both use this closed grammar. Never accept stored prose as a field name or value.
    private static final String TOKEN = "(" + String.join("|", VALUES.keySet()) + ")";
    public static final String PATTERN = "^DIFF1([|](" + String.join("|",LABELS.keySet()) + "|"
            + String.join("|",GRANTS.keySet()) + "):" + TOKEN + ":" + TOKEN + ")+$";
    private static final java.util.regex.Pattern FORMAT = java.util.regex.Pattern.compile(PATTERN);
    public static final List<String> ACTIONS = List.of("PATIENT_EDIT","BOX_EDIT","USER_UPDATED","USER_DISABLED",
            "REGISTRATION_APPROVE","REGISTRATION_REJECT","REGISTRATION_REOPEN","UPDATE_ROLE");
    private final String action;
    private final List<String> tokens = new ArrayList<>();

    private OperationChanges(String action) { this.action = action; }

    private void sensitive(String key, Object before, Object after) {
        if (!Objects.equals(before, after)) add(key, before == null ? "EMPTY" : "SET", after == null ? "EMPTY" : "SET");
    }

    private void add(String key, String before, String after) {
        tokens.add(key + ":" + before + ":" + after);
    }

    public static void patient(Patient before, Patient after) {
        var diff = new OperationChanges("PATIENT_EDIT");
        diff.sensitive("BAH",before.getBah(),after.getBah());
        diff.sensitive("SJH",before.getSjh(),after.getSjh());
        diff.sensitive("NAME",before.getName(),after.getName());
        diff.sensitive("CARD",before.getIdCard(),after.getIdCard());
        diff.sensitive("DATE",before.getRuyuan(),after.getRuyuan());
        diff.sensitive("TIME",before.getAdmissiontime(),after.getAdmissiontime());
        diff.sensitive("DEPT",before.getDepartment(),after.getDepartment());
        diff.sensitive("WARD",before.getBingqu(),after.getBingqu());
        diff.sensitive("BED",before.getChuangwei(),after.getChuangwei());
        diff.publish();
    }

    public static void box(ArchiveBoxRecord before, ArchiveBoxRecord after) {
        var diff = new OperationChanges("BOX_EDIT");
        diff.sensitive("BAH",before.getBah(),after.getBah());
        diff.sensitive("SJH",before.getSjh(),after.getSjh());
        diff.sensitive("BOX_NO",before.getBoxNo(),after.getBoxNo());
        diff.sensitive("EXPECTED",before.getExpectedBoxNo(),after.getExpectedBoxNo());
        diff.sensitive("REMARK",before.getRemark(),after.getRemark());
        String a = ArchiveBoxStatus.canonical(before.getStatus()), b = ArchiveBoxStatus.canonical(after.getStatus());
        if (!Objects.equals(a,b)) diff.add("BOX_STATUS",boxState(a),boxState(b));
        diff.publish();
    }
    private static String boxState(String value) {
        return value != null && ArchiveBoxStatus.SUPPORTED_STATUSES.contains(value) ? value : "UNKNOWN";
    }

    public static void account(String action, AuthUser before, String role, String status, String display) {
        var diff = new OperationChanges(action);
        if (!Objects.equals(before.getStatus(), status)) diff.add("ACCOUNT", state(before.getStatus()), state(status));
        if (!Objects.equals(before.getRoleCode(), role)) diff.add("ROLE", roleName(before.getRoleCode()), roleName(role));
        diff.sensitive("DISPLAY", before.getDisplayName(),display);
        diff.publish();
    }
    private static String state(String value) {
        return value != null && Set.of("active","disabled","pending","rejected").contains(value) ? value : "UNKNOWN";
    }
    private static String roleName(String value) {
        return value != null && ROLES.contains(value) ? value : "OTHER_ROLE";
    }

    public static void role(AuthRole before, String name, String description, Integer order,
                            List<String> previous, List<String> current) {
        var diff = new OperationChanges("UPDATE_ROLE");
        if (name != null) diff.sensitive("ROLE_NAME",before.getName(),name);
        if (description != null) diff.sensitive("DESC",before.getDescription(),description);
        if (order != null) diff.sensitive("SORT",before.getSortOrder(),order);
        var changed = new TreeSet<>(previous);
        changed.addAll(current);
        changed.removeIf(key -> previous.contains(key) == current.contains(key));
        boolean unknown = false;
        for (var permission : changed) {
            if (!Permissions.ALL_PERMISSIONS.contains(permission)) { unknown = true; continue; }
            boolean enabled = current.contains(permission);
            diff.add(permissionToken(permission), enabled ? "NO" : "YES",enabled ? "YES" : "NO");
        }
        if (unknown) diff.add("GRANTS","SET","SET");
        diff.publish();
    }

    private record Receipt(String action, String value) {}
    private void publish() {
        if (tokens.isEmpty() || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return;
        var receipt = new Receipt(action, PREFIX + String.join("|", tokens));
        var request = attributes.getRequest();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { request.setAttribute(KEY, receipt); }
        });
    }

    public static void annotate(HttpServletRequest request, Log log) {
        if (request.getAttribute(KEY) instanceof Receipt receipt && receipt.action().equals(log.getAuditAction())) {
            log.setAuditDescription(receipt.value());
        }
    }

    /** For list and detail views only. Keep the original tokens in storage and retention streams. */
    public static String display(String action, String raw) {
        if (raw == null || !raw.startsWith(PREFIX)) return raw;
        var changes = read(action, raw);
        if (changes.isEmpty()) return "未能识别字段变更";
        return changes.stream().map(c -> c.field() + " " + c.before() + " → " + c.after())
                .collect(Collectors.joining("；", "提交后变更 · ", ""));
    }

    public static List<Change> read(String action, String raw) {
        if (action == null || raw == null || raw.length() > 2048 || !ACTIONS.contains(action) || !raw.startsWith(PREFIX)
                || !FORMAT.matcher(raw).matches()) return List.of();
        var changes = new ArrayList<Change>();
        for (String part : raw.substring(PREFIX.length()).split("[|]")) {
            String[] tokens = part.split(":");
            String field = LABELS.getOrDefault(tokens[0], GRANTS.get(tokens[0]));
            String before = VALUES.get(tokens[1]);
            String after = tokens[1].equals(tokens[2]) ? "已修改（脱敏）" : VALUES.get(tokens[2]);
            changes.add(new Change(field,before,after));
        }
        return List.copyOf(changes);
    }
}
