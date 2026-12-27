package com.zjcxph.imgapi.service;

import com.zjcxph.imgapi.audit.UserOperation;
import com.zjcxph.imgapi.dto.req.UserOperationQuery;
import com.zjcxph.imgapi.dto.resp.UserOperationReport;
import com.zjcxph.imgapi.dto.resp.UserOperationReport.Count;
import com.zjcxph.imgapi.dto.resp.UserOperationReport.Row;
import com.zjcxph.imgapi.dto.resp.UserOperationReport.Source;
import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.mapper.LogMapper;
import com.zjcxph.imgapi.utils.AuditPayloadSanitizer;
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

    public UserOperationAuditService(LogMapper mapper) { this.mapper = mapper; }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 12)
    public UserOperationReport query(LocalDateTime start, LocalDateTime end, String username, String action,
                                     String outcome, LocalDateTime beforeTime, Long beforeId) {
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
        var query = new UserOperationQuery(start, until, username, action, outcome, beforeTime, beforeId);
        var actions = new ArrayList<Count>();
        var accounts = new ArrayList<Count>();
        long total = 0, denied = 0, failed = 0;
        for (var item : mapper.operationSummary(query)) {
            if ("account".equals(item.kind())) {
                accounts.add(new Count(item.value(), item.amount()));
            } else {
                actions.add(new Count(item.value(), item.amount()));
                total += item.amount();
                denied += item.denied();
                failed += item.failed();
            }
        }
        var labels = new LinkedHashMap<String,String>();
        for (var op : UserOperation.values()) labels.put(op.name(), op.label());
        var fetched = total == 0 ? List.<Source>of() : mapper.operationRows(query, PAGE_SIZE + 1);
        return new UserOperationReport(start.format(SECOND), end.format(SECOND), total, denied, failed,
                labels, actions, accounts, fetched.stream().limit(PAGE_SIZE).map(this::row).toList(), fetched.size() > PAGE_SIZE);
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
                note(source.action(), source.description()), source.inferred());
    }

    // Never project arbitrary historic descriptions, filenames, raw URLs, or request parameters.
    private static String note(String action, String description) {
        if (description == null || description.length() > 140) return null;
        if ((action.equals("OCR_BATCH_TRANSITION") || action.equals("CENSUS_TRANSITION"))
                && description.matches("请求(暂停|恢复|取消)")) return description;
        if (action.endsWith("_IMPORT") && description.matches(
                "预校验(未)?通过|正式导入未通过|正式导入 新增 [0-9]+ 更新 [0-9]+ 重复 [0-9]+")) return description;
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
