package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.service.ArchiveReconciliationService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/system/data-relations/reconciliation")
@RequirePermissions({"system:manage","record:manage"})
public class ArchiveReconciliationController {
    private final ArchiveReconciliationService service;
    public ArchiveReconciliationController(ArchiveReconciliationService service){this.service=service;}
    // Conversion failures must not expose the supplied cursor or become a 500.
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public org.springframework.http.ResponseEntity<Result<Void>> invalidArgument(HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return org.springframework.http.ResponseEntity.badRequest().body(Result.fail(400,"无效对账请求参数"));
    }
    @GetMapping("/rows")
    public Result<ArchiveReconciliationService.Page> rows(@RequestParam String kind,
            @RequestParam(required=false) Long after,@RequestParam(required=false) Long upper,
            @RequestParam(defaultValue="50") int limit,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return Result.success(service.page(kind,after,upper,limit));
    }
    @GetMapping("/sources/{kind}/{id}/fusion-preview")
    public Result<ArchiveReconciliationService.FusionPreview> fusionPreview(@PathVariable String kind,
            @PathVariable long id,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return Result.success(service.fusionPreview(kind,id));
    }
    @GetMapping("/master/{id}/support")
    public Result<Map<String,Object>> support(@PathVariable long id,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return Result.success(service.support(id));
    }
}
