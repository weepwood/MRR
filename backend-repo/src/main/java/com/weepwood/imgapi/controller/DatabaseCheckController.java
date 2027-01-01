package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.service.DatabaseCheckService;
import com.weepwood.imgapi.service.DatabaseCheckService.Snapshot;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/system/data-quality/database-check")
@RequirePermissions({"system:read", "system:manage"})
public class DatabaseCheckController {
    private final DatabaseCheckService checks;

    public DatabaseCheckController(DatabaseCheckService checks) { this.checks = checks; }

    @GetMapping
    public Result<Snapshot> latest() { return Result.success(checks.latest()); }

    @RequirePermissions({"system:read", "system:manage"})
    @PostMapping
    public Result<Snapshot> start() { return Result.success(checks.start()); }

    @RequirePermissions({"system:read", "system:manage"})
    @PostMapping("/{id}/cancel")
    public Result<Snapshot> cancel(@PathVariable String id) { return Result.success(checks.cancel(id)); }

    @GetMapping("/{id}/export")
    public ResponseEntity<byte[]> export(@PathVariable String id) {
        return ResponseEntity.ok().header("Cache-Control", "private, no-store")
                .header("Content-Type","text/csv;charset=UTF-8")
                .header("Content-Disposition","attachment; filename=MRR-database-check.csv")
                .body(checks.export(id));
    }
}
