package com.zjcxph.imgapi.dto.req;

import com.zjcxph.imgapi.audit.UserOperation;

import java.time.LocalDateTime;
import java.util.List;

/** Closed server-side catalog shared by collection, history lookup and labels. */
public record UserOperationQuery(
        LocalDateTime start, LocalDateTime until, String username, String action, String outcome,
        LocalDateTime beforeTime, Long beforeId) {
    public List<UserOperation.Route> getRoutes() { return UserOperation.ROUTES; }
    public List<String> getCodes() { return UserOperation.CODES; }
}
