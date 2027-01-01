package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.service.ArchiveHistoryService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class ArchiveHistoryController {
    private final ArchiveHistoryService history;

    public ArchiveHistoryController(ArchiveHistoryService history) {
        this.history = history;
    }

    public record Request(String sjh) {}
    public record Entry(String archiveId, String bah, String sjh, String name,
                        String department, String admissionTime, String relationState) {}

    @PostMapping("/api/v1/search/archive-history")
    @RequirePermissions({"search:read", "record:read"})
    public Result<List<Entry>> history(@RequestBody Request request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return Result.success(history.history(request.sjh(), 100).stream()
                .map(row -> new Entry(Long.toString(row.archiveId()), row.bah(), row.sjh(), row.name(),
                        row.department(), row.admissionTime(), "LINKED")).toList());
    }
}
