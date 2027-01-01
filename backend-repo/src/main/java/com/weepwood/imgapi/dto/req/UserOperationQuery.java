package com.weepwood.imgapi.dto.req;

import com.weepwood.imgapi.audit.UserOperation;

import java.time.LocalDateTime;
import java.util.List;

/** Closed server-side catalog shared by collection, history lookup and labels. */
public record UserOperationQuery(
        LocalDateTime start, LocalDateTime until, String username, String action, String outcome,
        LocalDateTime beforeTime, Long beforeId, boolean changesOnly) {
    public List<String> getChangeActions() { return com.weepwood.imgapi.audit.OperationChanges.ACTIONS; }
    public String getChangePattern() { return com.weepwood.imgapi.audit.OperationChanges.PATTERN; }
    public List<UserOperation.Route> getRoutes() { return UserOperation.ROUTES; }
    public List<String> getCodes() { return UserOperation.CODES; }
}
