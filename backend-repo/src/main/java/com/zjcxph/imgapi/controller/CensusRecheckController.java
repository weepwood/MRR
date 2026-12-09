package com.zjcxph.imgapi.controller;

import com.zjcxph.imgapi.annotation.RequirePermissions;
import com.zjcxph.imgapi.common.Result;
import com.zjcxph.imgapi.service.CensusRecheckService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/system/data-relations/census/rechecks")
@RequirePermissions({"system:manage","record:manage"})
public class CensusRecheckController {
    private final CensusRecheckService service;
    public CensusRecheckController(CensusRecheckService service){this.service=service;}
    @GetMapping("/{kind}/{job}/{entity}")
    public Result<CensusRecheckService.Recheck> recheck(@PathVariable String kind,@PathVariable long job,
            @PathVariable long entity,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return Result.success(service.recheck(kind,job,entity));
    }
}
