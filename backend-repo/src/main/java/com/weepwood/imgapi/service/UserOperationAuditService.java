package com.weepwood.imgapi.service;

import com.weepwood.imgapi.audit.OperationChanges;
import com.weepwood.imgapi.audit.UserOperation;
import com.weepwood.imgapi.dto.req.UserOperationQuery;
import com.weepwood.imgapi.dto.resp.UserOperationReport;
import com.weepwood.imgapi.dto.resp.UserOperationReport.Count;
import com.weepwood.imgapi.dto.resp.UserOperationReport.Row;
import com.weepwood.imgapi.dto.resp.UserOperationReport.Source;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.utils.AuditPayloadSanitizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

@Service
public class UserOperationAuditService {
    private static final DateTimeFormatter SECOND = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> OUTCOMES = Set.of("RETURNED", "DENIED", "FAILED", "OTHER");
    private static final int PAGE_SIZE = 25;
    private final LogMapper mapper;
    private UserOperationReport.Rules rules = new UserOperationReport.Rules(30,5,3);

    @Autowired
    void configure(@Value("${mrr.audit.behavior.queries:30}") int queries,
                   @Value("${mrr.audit.behavior.downloads:5}") int downloads,
                   @Value("${mrr.audit.behavior.denied:3}") int denied) {
        if (queries <= 0 || downloads <= 0 || denied <= 0) throw new IllegalArgumentException("预警阈值必须大于零");
        rules = new UserOperationReport.Rules(queries,downloads,denied);
    }

    private UserOperationReport.Alerts alerts(UserOperationQuery query) {
        var peaks = mapper.operationAlerts(query,rules);
        return new UserOperationReport.Alerts(rules, peaks.stream().limit(20).toList(), peaks.size() > 20);
    }

    /** Technical polling only returns a bounded count. Opening the report records a separate review. */
    @Transactional(readOnly = true, timeout = 9)
    public UserOperationReport.Watch watch() {
        var end = LocalDateTime.now().withNano(0);
        var start = end.minusMinutes(10).plusSeconds(1);
        var result = alerts(new UserOperationQuery(start,end.plusSeconds(1),null,null,null,null,null,false));
        return new UserOperationReport.Watch(start.format(SECOND),end.format(SECOND),result.items().size(),result.hasMore());
    }

    public UserOperationAuditService(LogMapper mapper) { this.mapper = mapper; }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 12)
    public UserOperationReport query(LocalDateTime start, LocalDateTime end, String username, String action,
                                     String outcome, LocalDateTime beforeTime, Long beforeId) {
        return query(start,end,username,action,outcome,beforeTime,beforeId,false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 12)
    public UserOperationReport query(LocalDateTime start, LocalDateTime end, String username, String action,
                                     String outcome, LocalDateTime beforeTime, Long beforeId, boolean changesOnly) {
        if ((start == null) != (end == null)) throw new BusinessException(400, "请选择完整的时间范围");
        if (end == null) {
            end = LocalDateTime.now().withNano(0);
            start = end.minusDays(1).plusSeconds(1);
        }
        if (start.getYear() < 1 || end.getYear() > 9999 || end.isBefore(start)
                || !end.isBefore(start.plusDays(7)) || start.getNano() != 0 || end.getNano() != 0) {
            throw new BusinessException(400, "按秒选择时间范围，单次最多 7 天");
        }
        LocalDateTime until = end.plusSeconds(1);
        if ((beforeTime == null) != (beforeId == null) || beforeTime != null &&
                (beforeId <= 0 || beforeTime.isBefore(start) || !beforeTime.isBefore(until) || beforeTime.getNano() % 1000 != 0)) {
            throw new BusinessException(400, "翻页位置无效");
        }
        username = optional(username);
        action = optional(action);
        outcome = optional(outcome);
        if ((username != null && (username.length() > 128 || username.chars().anyMatch(Character::isISOControl)))
                || (action != null && !UserOperation.CODES.contains(action))
                || (outcome != null && !OUTCOMES.contains(outcome))) {
            throw new BusinessException(400, "操作审计筛选条件无效");
        }
        var query = new UserOperationQuery(start, until, username, action, outcome, beforeTime, beforeId, changesOnly);
        var actions = new ArrayList<Count>();
        var accounts = new ArrayList<Count>();
        var days = new java.util.TreeMap<String,UserOperationReport.Day>();
        var hours = new java.util.TreeMap<String,Long>();
        for (int i=0;i<24;i++) hours.put(i<10?"0"+i:String.valueOf(i),0L);
        long total = 0, denied = 0, failed = 0, exports = 0, downloads = 0, changes = 0;
        for (var item : mapper.operationSummary(query)) {
            if ("account".equals(item.kind())) {
                accounts.add(new Count(item.value(), item.amount()));
            } else if ("day".equals(item.kind())) {
                days.put(item.value(),new UserOperationReport.Day(item.value(),item.amount(),item.exports(),item.downloads()));
            } else if ("hour".equals(item.kind())) {
                hours.put(item.value(),item.amount());
            } else if ("action".equals(item.kind())) {
                exports += item.exports();
                downloads += item.downloads();
                changes += item.changes();
                actions.add(new Count(item.value(), item.amount()));
                total += item.amount();
                denied += item.denied();
                failed += item.failed();
            }
        }
        for (var d=start.toLocalDate();!d.isAfter(end.toLocalDate());d=d.plusDays(1)) {
            days.putIfAbsent(d.toString(),new UserOperationReport.Day(d.toString(),0,0,0));
        }
        var analysis = new UserOperationReport.Analysis(List.copyOf(days.values()),
                hours.entrySet().stream().map(e -> new Count(e.getKey(),e.getValue())).toList(),exports,downloads,changes);
        var labels = new LinkedHashMap<String,String>();
        for (var op : UserOperation.values()) labels.put(op.name(), op.label());
        var fetched = total == 0 ? List.<Source>of() : mapper.operationRows(query, PAGE_SIZE + 1);
        return new UserOperationReport(start.format(SECOND), end.format(SECOND), total, denied, failed,
                labels, actions, accounts, fetched.stream().limit(PAGE_SIZE).map(this::row).toList(), fetched.size() > PAGE_SIZE,
                analysis, alerts(query));
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private Row row(Source source) {
        String time = source.time().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        String request = source.requestId();
        String target = AuditPayloadSanitizer.protectedTarget(source.target());
        String fingerprint = target != null && target.startsWith("hmac:v1:") ? target.substring(8, 20) : null;
        return new Row(Long.toString(source.id()), time, source.username(), source.clientIp(),
                request != null && request.matches("[0-9a-f]{16}") ? request : null,
                source.action(), source.outcome(), source.status(), fingerprint,
                note(source.action(), source.description()), source.inferred(),
                OperationChanges.read(source.action(),source.description()));
    }

    // Never project arbitrary historic descriptions, filenames, raw URLs, or request parameters.
    private static String note(String action, String description) {
        if (description == null || description.length() > 140) return null;
        if ((action.equals("OCR_BATCH_TRANSITION") || action.equals("CENSUS_TRANSITION"))
                && description.matches("请求(暂停|恢复|取消)")) return description;
        if (action.endsWith("_IMPORT") && description.matches(
                "预校验(未)?通过|正式导入未通过|正式导入 新增 [0-9]+ 更新 [0-9]+ 重复 [0-9]+")) return description;
        if (action.equals("STATISTICS_IMPORT") && description.matches(
                "正式导入 新增 [0-9]+ 匹配 [0-9]+ 变化 [0-9]+ 重复 [0-9]+")) return description;
        if (action.equals("REPAIR_EVENT") && description.matches(
                "(SUPERSEDED #[0-9]+, )?(PROPOSED|APPROVED|APPLIED|VERIFIED|CANCELLED|COMPENSATED|SUPERSEDED) #[0-9]+")) {
            return description.replace("SUPERSEDED", "替代旧工单").replace("PROPOSED", "提交工单")
                    .replace("APPROVED", "审批通过").replace("APPLIED", "执行关联").replace("VERIFIED", "复验通过")
                    .replace("CANCELLED", "取消工单").replace("COMPENSATED", "补偿关联");
        }
        if (action.equals("EXPORT_TRANSFER")) {
            if (description.startsWith("INTERRUPTED ")) return "传输中断";
            if (description.startsWith("NOT_STARTED ")) return "未开始传输";
            if (description.startsWith("WRITTEN ")) return "服务端已写出，客户端接收情况未知";
        }
        return null;
    }
}
