package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ClassificationController;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.AutomaticClassificationMapper;
import com.weepwood.imgapi.mapper.ClassificationCatalogMapper;
import com.weepwood.imgapi.mapper.ClassificationMapper;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.ocr.OcrModels.Job;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.AutomaticClassificationService;
import com.weepwood.imgapi.service.ClassificationCatalogService;
import com.weepwood.imgapi.service.OcrBatchService;
import com.weepwood.imgapi.service.ClassificationService;
import com.weepwood.imgapi.service.OcrJobService;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClassificationBoundaryTest {
    private final OcrMapper ocr = mock(OcrMapper.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final ClassificationMapper mapper = mock(ClassificationMapper.class);
    private final OcrJobService jobs = new OcrJobService(ocr, null, access, null, null, null, null,
            new ClassificationService(mapper, ocr), null);
    private final ClassificationController controller = new ClassificationController(jobs, null, null);

    private void setupJob(long owner) {
        AuthSession actor = new AuthSession();
        actor.setId(42L);
        AuthContext.setCurrentUser(actor);
        when(access.require(42L, "record:read", "classification:read")).thenReturn(actor);
        Job job = new Job();
        job.setOwnerUserId(owner);
        when(ocr.job("job")).thenReturn(job);
    }

    @AfterEach
    void clear() {
        AuthContext.clear();
    }

    @Test
    void otherOwnersCannotReadSuggestions() {
        setupJob(43L);
        assertThatThrownBy(() -> controller.suggestions("job", 0))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(403));
        verifyNoInteractions(mapper);
    }

    @Test
    void suggestionsKeepJsonAndClampNegativeCursor() {
        setupJob(42L);
        var row = new ClassificationMapper.Suggestion();
        row.setId(5L);
        row.setJobId("job");
        row.setScanId(73);
        row.setOriginalType(1);
        row.setSuggestedType(2);
        row.setRuleScore(0.5);
        row.setOcrConfidence(0.9);
        row.setReviewStatus("PENDING");
        row.setOcrContentHash("synthetic");
        row.setOcrResultVersion("result");
        row.setRuleSetVersion("rule");
        row.setLexiconVersion("lexicon");
        row.setReasonCode("EXACT_TITLE");
        row.setMatchedRules("[1]");
        row.setExcludedRules("[2]");
        row.setAutoStatus("SKIPPED");
        row.setAutoEligible(true);
        row.setOriginalTypeVersion(9L);
        when(mapper.suggestions("job", 0L)).thenReturn(List.of(row));
        var response = controller.suggestions("job", -1).getData();
        assertThat(response).hasSize(1);
        assertSameJson(response.getFirst(), row);
    }

    @Test
    void catalogChecksConfigPermissionBeforeListingVersions() {
        var catalog = mock(ClassificationCatalogMapper.class);
        var service = new ClassificationCatalogService(catalog, mapper, ocr, access, null);
        var actor = new AuthSession();
        actor.setId(42L);
        var row = new ClassificationCatalogMapper.Version("v2", "synthetic", "DRAFT");
        when(catalog.versions()).thenReturn(List.of(row));
        assertSameJson(service.versions(actor).getFirst(), row);
        var order = inOrder(access, catalog);
        order.verify(access).require(42L, "ocr:config");
        order.verify(catalog).versions();
    }

    @Test
    void rollbackPreviewChecksOwnershipAndPermissionsBeforeClampedRead() {
        var automatic = mock(AutomaticClassificationMapper.class);
        var batches = mock(OcrBatchService.class);
        var service = new AutomaticClassificationService(automatic, mapper, null, ocr, null, access,
                null, null, null, jobs, batches, null);
        try {
            var actor = new AuthSession();
            actor.setId(42L);
            var row = new AutomaticClassificationMapper.Revert(99L, 73, 2, 9L, true);
            when(automatic.preview("batch", 0L, 100)).thenReturn(List.of(row));
            assertSameJson(service.preview(actor, "batch", -1, 101).getFirst(), row);
            var order = inOrder(batches, access, automatic);
            order.verify(batches).owned(actor, "batch");
            order.verify(access).require(42L, "classification:review", "classification:override");
            order.verify(automatic).preview("batch", 0L, 100);
        } finally {
            service.close();
        }
    }

    private void assertSameJson(Object response, Object original) {
        var json = JsonMapper.builder().build();
        tools.jackson.databind.JsonNode actual = json.valueToTree(response);
        assertThat(actual).isEqualTo(json.valueToTree(original));
    }
}
