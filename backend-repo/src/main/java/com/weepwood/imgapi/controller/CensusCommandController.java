package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.service.ScanCensusService;
import com.weepwood.imgapi.service.ShelfCensusService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;
import java.util.Set;

/** Explicit governance operations only; no medical business table writes. */
@RestController
@RequestMapping("/api/v1/system/data-relations/census")
@RequirePermissions({"system:manage","record:manage"})
public class CensusCommandController {
    private final ScanCensusService scan;
    private final ShelfCensusService shelf;
    public CensusCommandController(ScanCensusService scan,ShelfCensusService shelf){this.scan=scan;this.shelf=shelf;}

    public record ScanCreate(String creationKey,boolean automatic) {}
    public record ShelfCreate(String creationKey,String from,String to,boolean automatic) {}
    public record Advance(String revision,Integer batchSize) {}
    public record Transition(String revision) {}
    private static void noStore(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}
    private static UUID key(String value) {
        if(value==null || !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new BusinessException(400,"需要有效的创建请求UUID");
        return UUID.fromString(value);
    }
    private static long number(String value,boolean allowZero) {
        try {
            if(value==null || !value.matches("[0-9]{1,19}")) throw new NumberFormatException();
            long result=Long.parseLong(value);
            if(!allowZero && result==0) throw new NumberFormatException();
            return result;
        } catch(NumberFormatException invalid){throw new BusinessException(400,"无效编号或任务版本");}
    }
    private static String action(String value) {
        if(!Set.of("PAUSE","RESUME","CANCEL").contains(value))
            throw new BusinessException(400,"无效任务操作");
        return value;
    }

    @PostMapping("/scan/jobs")
    @RequirePermissions({"system:manage","record:manage"})
    public Result<ScanCensusService.Job> createScan(@RequestBody ScanCreate body,HttpServletResponse response) {
        noStore(response);return Result.success(scan.create(body.automatic(),key(body.creationKey())));
    }
    @PostMapping("/shelf/jobs")
    @RequirePermissions({"system:manage","record:manage"})
    public Result<ShelfCensusService.Job> createShelf(@RequestBody ShelfCreate body,HttpServletResponse response) {
        noStore(response);return Result.success(shelf.create(number(body.from(),false),number(body.to(),false),body.automatic(),key(body.creationKey())));
    }
    @PostMapping("/scan/{id}/advance")
    @RequirePermissions({"system:manage","record:manage"})
    public Result<ScanCensusService.Job> advanceScan(@PathVariable long id,@RequestBody Advance body,HttpServletResponse response) {
        noStore(response);return Result.success(scan.advance(id,number(body.revision(),true),body.batchSize()==null?250:body.batchSize()));
    }
    @PostMapping("/shelf/{id}/advance")
    @RequirePermissions({"system:manage","record:manage"})
    public Result<ShelfCensusService.Job> advanceShelf(@PathVariable long id,@RequestBody Transition body,HttpServletResponse response) {
        noStore(response);return Result.success(shelf.advance(id,number(body.revision(),true)));
    }
    @PostMapping("/scan/{id}/transition/{operation}")
    @RequirePermissions({"system:manage","record:manage"})
    public Result<ScanCensusService.Job> transitionScan(@PathVariable long id,@PathVariable String operation,@RequestBody Transition body,HttpServletResponse response) {
        noStore(response);return Result.success(scan.transition(id,number(body.revision(),true),action(operation)));
    }
    @PostMapping("/shelf/{id}/transition/{operation}")
    @RequirePermissions({"system:manage","record:manage"})
    public Result<ShelfCensusService.Job> transitionShelf(@PathVariable long id,@PathVariable String operation,@RequestBody Transition body,HttpServletResponse response) {
        noStore(response);return Result.success(shelf.transition(id,number(body.revision(),true),action(operation)));
    }
}
