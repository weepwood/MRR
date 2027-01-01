package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.service.OcrBatchService;
import com.weepwood.imgapi.service.AutomaticClassificationService;
import com.weepwood.imgapi.service.OcrBatchService.*;
import com.weepwood.imgapi.utils.AuthContext;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController @RequestMapping("/api/v1/ocr/batches")
@RequirePermissions({"record:read","ocr:run","ocr:batch-run"})
public class OcrBatchController {
    private final OcrBatchService service;
    private final AutomaticClassificationService automatic;
    public OcrBatchController(OcrBatchService service,AutomaticClassificationService automatic) {this.service=service;this.automatic=automatic;}
    @ModelAttribute public void privateResponse(HttpServletResponse response) {response.setHeader("Cache-Control","private, no-store");}
    @PostMapping("/preview") @RequirePermissions({"record:read","ocr:run","ocr:batch-run"})
    public Result<Preview> preview(@RequestBody Request request) {return Result.success(service.preview(AuthContext.getCurrentUser(),request));}
    @PostMapping @RequirePermissions({"record:read","ocr:run","ocr:batch-run"})
    public Result<View> create(@RequestBody Request request) {return Result.success(service.create(AuthContext.getCurrentUser(),request));}
    @GetMapping public Result<List<View>> list(@RequestParam(defaultValue="") String after) {return Result.success(service.list(AuthContext.getCurrentUser(),after));}
    @GetMapping("/{id}") public Result<View> get(@PathVariable String id) {return Result.success(service.get(AuthContext.getCurrentUser(),id));}
    @GetMapping("/{id}/jobs") public Result<List<String>> children(@PathVariable String id,@RequestParam(defaultValue="") String after) {return Result.success(service.children(AuthContext.getCurrentUser(),id,after));}
    @PostMapping("/{id}/{action:pause|resume|cancel}") @RequirePermissions({"record:read","ocr:run","ocr:batch-run"})
    public Result<View> action(@PathVariable String id,@PathVariable String action) {return Result.success(service.action(AuthContext.getCurrentUser(),id,action));}
    @GetMapping("/{id}/rollback/preview") @RequirePermissions({"ocr:batch-run","record:read","classification:review","classification:override"})
    public Result<List<AutomaticClassificationService.RollbackPreview>> previewRollback(@PathVariable String id,@RequestParam(defaultValue="0") long after,@RequestParam(defaultValue="50") int limit) {
        return Result.success(automatic.preview(AuthContext.getCurrentUser(),id,after,limit));
    }
    @PostMapping("/{id}/rollback") @RequirePermissions({"ocr:batch-run","record:read","classification:review","classification:override"})
    public org.springframework.http.ResponseEntity<Result<Void>> rejectLegacyRollback(@PathVariable String id) {
        return org.springframework.http.ResponseEntity.status(409)
                .body(Result.fail(409, "旧版回退请求不再受理，请刷新页面并重新预览"));
    }
    @PostMapping("/{id}/rollback/v2") @RequirePermissions({"ocr:batch-run","record:read","classification:review","classification:override"})
    public Result<AutomaticClassificationService.RollbackResult> rollback(@PathVariable String id,@RequestBody AutomaticClassificationService.RollbackRequest request) {
        return Result.success(automatic.rollback(AuthContext.getCurrentUser(),id,request));
    }
}
