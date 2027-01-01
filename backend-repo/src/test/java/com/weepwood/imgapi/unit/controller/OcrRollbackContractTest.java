package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.OcrBatchController;
import com.weepwood.imgapi.handler.GlobalExceptionHandler;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.service.AutomaticClassificationService;
import com.weepwood.imgapi.service.AutomaticClassificationService.RollbackPreview;
import com.weepwood.imgapi.service.AutomaticClassificationService.RollbackRequest;
import com.weepwood.imgapi.service.OcrBatchService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class OcrRollbackContractTest {
    @Test void v2BindsPreviewAndLegacyNeverCallsWriteService() throws Exception {
        var automatic = mock(AutomaticClassificationService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new OcrBatchController(mock(OcrBatchService.class), automatic))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new AuthorizationInterceptor()).build();
        String old = "/api/v1/ocr/batches/synthetic/rollback";
        String current = old + "/v2";
        var actor = new AuthSession();
        actor.setId(42L);
        actor.setUsername("synthetic-operator");
        actor.setRoleCode("OPERATOR");
        actor.setPermissions(List.of("record:read", "ocr:batch-run", "ocr:run", "classification:review"));
        for (var route : List.of(old, current)) {
            assertThat(mvc.perform(post(route)).andReturn().getResponse().getStatus()).isEqualTo(401);
            var request = post(route).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor);
            assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).isEqualTo(403);
        }
        actor.setPermissions(List.of("record:read", "ocr:batch-run", "ocr:run", "classification:review", "classification:override"));
        var legacy = mvc.perform(post(old).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor)
                .contentType("application/json").content("{\"afterAuditId\":0,\"limit\":50}")).andReturn().getResponse();
        assertThat(legacy.getStatus()).isEqualTo(409);
        verifyNoInteractions(automatic);
        var response = mvc.perform(post(current).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor)
                .contentType("application/json").content("""
                {"afterAuditId":4,"limit":50,"expectedRows":[
                  {"auditId":9,"scanId":11,"newType":3,"typeVersion":7,"eligible":true}]}
                """)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        verify(automatic).rollback(any(),eq("synthetic"),
                eq(new RollbackRequest(4L,50,List.of(new RollbackPreview(9L,11,3,7L,true)))));
    }
}
