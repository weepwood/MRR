package com.weepwood.imgapi.ocr;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.weepwood.imgapi.config.OcrRuntimeProperties;
import com.weepwood.imgapi.service.SystemSettingService;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Evidence lives in an immutable operator-controlled local file, never in a web approval checkbox. */
@Component
public class OcrQualityGate {
    private static final int MAX_BYTES = 65536;
    private static final ObjectReader REPORT = OcrProtocol.JSON.reader()
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private final OcrRuntimeProperties properties;
    private final SystemSettingService settings;

    public OcrQualityGate(OcrRuntimeProperties properties, SystemSettingService settings) {
        this.properties = properties;
        this.settings = settings;
    }

    public boolean enabled() {
        return properties.isAutoApplyAllowed()
                && "true".equalsIgnoreCase(settings.getSetting("classificationAutoApplyEnabled"));
    }

    public String checksum() {
        return properties.getValidationReportSha256();
    }

    public List<Integer> types(String rule, String model) {
        var allowed = properties.getAutoTypes();
        if (allowed == null || allowed.isEmpty() || !enabled()) return List.of();
        try {
            String pin = checksum();
            if (!isDigest(pin) || !isDigest(model) || rule == null || rule.isBlank()) return List.of();
            Path path = Path.of(properties.getValidationReport());
            if (!Files.isRegularFile(path)) return List.of();
            byte[] bytes;
            try (var input = Files.newInputStream(path)) {
                bytes = input.readNBytes(MAX_BYTES + 1);
            }
            if (bytes.length > MAX_BYTES || !DigestUtils.sha256Hex(bytes).equalsIgnoreCase(pin)) return List.of();
            JsonNode report = REPORT.readTree(bytes);
            if (!validReport(report, rule, model)) return List.of();
            JsonNode categories = report.path("byType");
            return allowed.stream().filter(type -> type != null && type >= 1 && type <= 15)
                    .filter(type -> count(categories.path(type.toString()), "count") >= 30)
                    .sorted().toList();
        } catch (IOException | RuntimeException invalidEvidence) {
            return List.of();
        }
    }

    public boolean permits(String rule, String model, int type) {
        return type >= 1 && type <= 15 && types(rule, model).contains(type);
    }

    private static boolean isDigest(String value) {
        return value != null && value.matches("[a-fA-F0-9]{64}");
    }

    private static int count(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isIntegralNumber() && value.canConvertToInt() ? value.intValue() : -1;
    }

    private static boolean validReport(JsonNode report, String rule, String model) {
        int total = count(report, "totalPages");
        int clear = count(report, "clearPrintedPages");
        int candidates = count(report, "autoCandidates");
        JsonNode cer = report.path("clearPrintedCer");
        JsonNode categories = report.path("byType");
        if (count(report, "schemaVersion") != 1 || !report.path("independent").booleanValue()
                || !rule.equals(report.path("ruleVersion").textValue())
                || !model.equals(report.path("modelChecksum").textValue())
                || total < 2000 || clear < 100 || clear > total || candidates < 600 || candidates > total
                || count(report, "autoErrors") != 0 || !cer.isNumber() || cer.decimalValue().signum() < 0
                || cer.decimalValue().compareTo(new BigDecimal("0.05")) > 0 || !categories.isObject()) return false;

        // Reports may list a subset, but cannot claim more classified pages than candidates.
        int remaining = candidates;
        for (JsonNode category : categories) {
            int size = count(category, "count");
            if (size < 0 || size > remaining || count(category, "errors") != 0) return false;
            remaining -= size;
        }
        return true;
    }
}
