package com.weepwood.imgapi.service;

import java.util.List;
import java.util.Map;

public interface DataQualityService {

    Map<String, Object> getSummary();

    List<Map<String, Object>> getIssues(int limit);

    List<Map<String, Object>> getIssues(int limit, long runId);

    Map<String, Object> getIssue(long issueId);

    Map<String, Object> previewRepair(long issueId);

    Map<String, Object> runChecks(String triggeredBy);

    Map<String, Object> submitRun(String triggeredBy, Long actorId);

    Map<String, Object> getRun(long runId);

    Map<String, Object> cancelRun(long runId, long actorId);
}
