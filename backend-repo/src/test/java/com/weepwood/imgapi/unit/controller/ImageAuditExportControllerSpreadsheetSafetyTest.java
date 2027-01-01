package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.controller.ImageAuditExportController;
import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.service.LogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ImageAuditExportControllerSpreadsheetSafetyTest {

    @Mock
    private LogService logService;

    @Test
    void shouldPreventFormulaInterpretationInAuditCsv() throws Exception {
        Log event = new Log();
        event.setUsername("=2+2");
        event.setAuditTarget("sjh:000123");
        event.setAuditDescription("@NOW()");
        event.setRequestUri("+malicious");
        event.setClientIp("192.0.2.1");
        doAnswer(call -> {
            call.getArgument(1, LogService.AuditRowWriter.class).write(event);
            return null;
        }).when(logService).streamImageAuditLogs(any(), any());

        ImageAuditExportController controller = new ImageAuditExportController(logService);
        ResponseEntity<StreamingResponseBody> response = controller.export(
                "all", null, null, null, null, null, null, null, null);

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        response.getBody().writeTo(output);
        String csv = output.toString(StandardCharsets.UTF_8);
        assertThat(csv).contains("\"'=2+2\"");
        assertThat(csv).contains("\"'000123\"");
        assertThat(csv).contains("\"'@NOW()\"");
        assertThat(csv).contains("\"'+malicious\"");
        assertThat(csv).contains("\"192.0.2.1\"");
    }

    @Test
    void invalidScopeNeverStartsAnUnrestrictedDownload() {
        var controller = new ImageAuditExportController(logService);
        for (String scope : new String[]{"unknown", "user", "target"}) {
            assertThatIllegalArgumentException().isThrownBy(() ->
                    controller.export(scope, " ", null, null, null, null, null, null, null));
        }
        assertThatIllegalArgumentException().isThrownBy(() ->
                controller.export("target", "[REDACTED]", null, null, null, null, null, null, null));
        verifyNoInteractions(logService);
    }
}
