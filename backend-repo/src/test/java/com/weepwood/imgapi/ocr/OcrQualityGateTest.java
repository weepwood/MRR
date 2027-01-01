package com.weepwood.imgapi.ocr;

import com.weepwood.imgapi.config.OcrRuntimeProperties;
import com.weepwood.imgapi.service.SystemSettingService;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OcrQualityGateTest {
    @TempDir Path root;
    @Test void requiresPinnedIndependentEvidenceAndExactRuleAndModelVersion() throws Exception {
        var properties=new OcrRuntimeProperties();var settings=mock(SystemSettingService.class);
        when(settings.getSetting("classificationAutoApplyEnabled")).thenReturn("true");
        var gate=new OcrQualityGate(properties,settings);
        assertThat(gate.permits("rules","a".repeat(64),3)).isFalse();
        properties.setAutoApplyAllowed(true);properties.setAutoTypes(Set.of(3));
        String report="{\"schemaVersion\":1,\"independent\":true,\"ruleVersion\":\"rules\",\"modelChecksum\":\""+"a".repeat(64)+"\",\"totalPages\":2000,\"autoCandidates\":600,\"autoErrors\":0,\"clearPrintedPages\":100,\"clearPrintedCer\":0.03,\"byType\":{\"3\":{\"count\":600,\"errors\":0}}}";
        Path file=root.resolve("validation.json");Files.writeString(file,report);
        properties.setValidationReport(file.toString());properties.setValidationReportSha256(DigestUtils.sha256Hex(report));
        assertThat(gate.permits("rules","a".repeat(64),3)).isTrue();
        assertThat(gate.permits("changed","a".repeat(64),3)).isFalse();
        assertThat(gate.permits("rules","b".repeat(64),3)).isFalse();
        assertThat(gate.permits("rules","a".repeat(64),11)).isFalse();
        String split = report.replace("0.03","0.05").replace("\"count\":600",
                "\"count\":30,\"errors\":0},\"4\":{\"count\":570");
        properties.setAutoTypes(Set.of(4, 3, 16));
        Files.writeString(file, split);
        properties.setValidationReportSha256(DigestUtils.sha256Hex(split));
        assertThat(gate.types("rules","a".repeat(64))).containsExactly(3, 4);
        for (String invalid : new String[] {
                report.replace("Errors\":0","Errors\":0.5"),
                report.replace("errors\":0","errors\":4294967296"),
                report.replace("true","\"true\""),
                report.replace("0.03","\"0.03\""),
                report.replace("0.03","0.050000000000000001"),
                report.replace("Pages\":100","Pages\":2001"),
                report.replace("Candidates\":600","Candidates\":2001"),
                report.replace("count\":600","count\":601"),
                report.replace("count\":600","count\":29"),
                report.replace("Errors\":0","Errors\":1,\"autoErrors\":0"),
                split.replace("570","571"),
                report + " {}"
        }) {
            Files.writeString(file, invalid);
            properties.setValidationReportSha256(DigestUtils.sha256Hex(invalid));
            assertThat(gate.types("rules","a".repeat(64))).as(invalid).isEmpty();
        }
        properties.setValidationReportSha256(DigestUtils.sha256Hex(report));
        Files.writeString(file,report.replace("\"autoErrors\":0","\"autoErrors\":1"));
        assertThat(gate.permits("rules","a".repeat(64),3)).isFalse();
    }
}
