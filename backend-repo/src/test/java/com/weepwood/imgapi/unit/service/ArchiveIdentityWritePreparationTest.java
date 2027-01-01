package com.weepwood.imgapi.unit.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.entity.ArchiveIdentitySource.SourceKind;
import com.weepwood.imgapi.entity.ArchiveIdentitySource.SourceSnapshot;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.Observation;
import com.weepwood.imgapi.repository.ArchiveIdentityPeerObservation.Summary;
import com.weepwood.imgapi.repository.ArchiveIdentityPeerObservation.State;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.SourceObservation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.SourceState;
import com.weepwood.imgapi.service.ArchiveIdentityWritePreparation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.RegistrationState;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.ReviewState;
import com.weepwood.imgapi.service.ArchiveIdentityWritePreparation.*;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.weepwood.imgapi.service.ArchiveIdentityWritePreparation.prepare;
import static com.weepwood.imgapi.service.ArchiveIdentityWritePreparation.recheck;
import static org.assertj.core.api.Assertions.assertThat;

class ArchiveIdentityWritePreparationTest {
    private static final String SOURCE = "a".repeat(64);
    private static final String VERSION = "b".repeat(64);
    private static final String MATERIAL = "c".repeat(64);
    private static final UUID REF = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static SourceSnapshot source(Long linked) {
        return new SourceSnapshot(SourceKind.STATISTICS, 17, "10000001", "20000001", linked, SOURCE);
    }

    private static Intent intent(Operation operation, SourceSnapshot source, Long target) {
        return new Intent(operation, source, target, REF, MATERIAL);
    }

    private static Observation observation(Long target, String version) {
        return new Observation("COMPLETE", target == null ? "NO_MATCH" : "UNIQUE_MATCH",
                target == null ? null : target.toString(), target == null ? 0 : 1,
                RegistrationState.ALLOCATED, 1, 2, 1,
                target == null ? ReviewState.CREATE_EVIDENCE_REQUIRED : ReviewState.EXISTING_MASTER_REVIEW,
                version);
    }

    @Test
    void createAndAttachRemainDifferentReviewIntents() {
        var create = intent(Operation.CREATE, source(null), null);
        var attach = intent(Operation.ATTACH_EXISTING, source(null), 42L);
        assertThat(prepare(create, observation(null, VERSION)).decision()).isEqualTo(Decision.OBSERVATION_MATCHED_REVIEW_ONLY);
        assertThat(prepare(attach, observation(42L, VERSION)).decision()).isEqualTo(Decision.OBSERVATION_MATCHED_REVIEW_ONLY);
        assertThat(prepare(create, observation(42L, VERSION)).decision()).isEqualTo(Decision.TARGET_CHANGED);
        assertThat(prepare(attach, observation(null, VERSION)).decision()).isEqualTo(Decision.TARGET_CHANGED);
        assertThat(prepare(attach, observation(43L, VERSION)).review()).isNull();
    }

    @Test
    void existingLinkNeverBecomesOrdinaryCreateOrAttach() {
        for (long linked : new long[]{42L, 43L}) {
            assertThat(prepare(intent(Operation.ATTACH_EXISTING, source(linked), 42L), observation(42L, VERSION)).decision())
                    .isEqualTo(Decision.SOURCE_ALREADY_LINKED);
            assertThat(prepare(intent(Operation.CREATE, source(linked), null), observation(null, VERSION)).decision())
                    .isEqualTo(Decision.SOURCE_ALREADY_LINKED);
        }
    }

    @Test
    void correctionIsNotAnExecutableVariantOfAttach() {
        var result = prepare(intent(Operation.CORRECT_IDENTITY, source(42L), 42L), observation(42L, VERSION));
        assertThat(result.decision()).isEqualTo(Decision.CORRECTION_REVIEW_REQUIRED);
        assertThat(result.review()).isNull();
    }

    @Test
    void registrationAndRevisionGapsCannotProduceAReview() {
        var request = intent(Operation.CREATE, source(null), null);
        for (var bad : new Observation[]{
                null,
                observation(null, null),
                new Observation("COMPLETE", "NO_MATCH", null, 0, RegistrationState.UNKNOWN,
                        0, 2, 1, ReviewState.REGISTRATION_REQUIRED, null),
                new Observation("COMPLETE", "NO_MATCH", null, 0, RegistrationState.ALLOCATED,
                        1, 51, 1, ReviewState.CREATE_EVIDENCE_REQUIRED, VERSION),
                new Observation("COMPLETE", "NO_MATCH", null, 0, RegistrationState.ALLOCATED,
                        1, 2, 2, ReviewState.CREATE_EVIDENCE_REQUIRED, VERSION)
        }) {
            var result = prepare(request, bad);
            assertThat(result.decision()).isEqualTo(Decision.IDENTITY_REVIEW_REQUIRED);
            assertThat(result.review()).isNull();
        }
    }

    @Test
    void recheckBindsSourceIdentityRawCodesLinkAndFingerprint() {
        var request = intent(Operation.ATTACH_EXISTING, source(null), 42L);
        var review = prepare(request, observation(42L, VERSION)).review();
        for (var changed : new SourceSnapshot[]{
                new SourceSnapshot(SourceKind.SCAN, 17, "10000001", "20000001", null, SOURCE),
                new SourceSnapshot(SourceKind.STATISTICS, 18, "10000001", "20000001", null, SOURCE),
                new SourceSnapshot(SourceKind.STATISTICS, 17, "010000001", "20000001", null, SOURCE),
                new SourceSnapshot(SourceKind.STATISTICS, 17, "10000001", "20000002", null, SOURCE),
                new SourceSnapshot(SourceKind.STATISTICS, 17, "10000001", "20000001", 42L, SOURCE),
                new SourceSnapshot(SourceKind.STATISTICS, 17, "10000001", "20000001", null, "d".repeat(64))
        }) {
            assertThat(recheck(review, intent(Operation.ATTACH_EXISTING, changed, 42L), observation(42L, VERSION)))
                    .isEqualTo(Decision.SOURCE_CHANGED);
        }
        assertThat(recheck(review, request, observation(42L, VERSION))).isEqualTo(Decision.OBSERVATION_MATCHED_REVIEW_ONLY);
    }

    @Test
    void recheckRejectsChangedIntentTargetMaterialAndIdentityRevision() {
        var request = intent(Operation.ATTACH_EXISTING, source(null), 42L);
        var review = prepare(request, observation(42L, VERSION)).review();
        assertThat(recheck(review, intent(Operation.CREATE, source(null), null), observation(null, VERSION)))
                .isEqualTo(Decision.TARGET_CHANGED);
        assertThat(recheck(review, intent(Operation.ATTACH_EXISTING, source(null), 43L), observation(43L, VERSION)))
                .isEqualTo(Decision.TARGET_CHANGED);
        assertThat(recheck(review, request, observation(43L, VERSION))).isEqualTo(Decision.TARGET_CHANGED);
        assertThat(recheck(review, new Intent(Operation.ATTACH_EXISTING, source(null), 42L, REF, "d".repeat(64)), observation(42L, VERSION)))
                .isEqualTo(Decision.MATERIAL_CHANGED);
        assertThat(recheck(review, new Intent(Operation.ATTACH_EXISTING, source(null), 42L,
                UUID.fromString("00000000-0000-0000-0000-000000000002"), MATERIAL), observation(42L, VERSION)))
                .isEqualTo(Decision.MATERIAL_CHANGED);
        assertThat(recheck(review, request, observation(42L, "d".repeat(64))))
                .isEqualTo(Decision.REVISION_CHANGED);
        assertThat(recheck(null, request, observation(42L, VERSION))).isEqualTo(Decision.INVALID_INTENT);
    }

    @Test
    void sourceKeyAndMasterStorageBoundaryAreValidatedWithoutEightDigitUiLimit() {
        var oversized = new SourceSnapshot(SourceKind.STATISTICS, 17, "1".repeat(65), null, null, SOURCE);
        var wideId = new SourceSnapshot(SourceKind.STATISTICS, (long) Integer.MAX_VALUE + 1, "123", null, null, SOURCE);
        var wideBoxId = new SourceSnapshot(SourceKind.BOX, Long.MAX_VALUE, "123456789", "1234567890", null, SOURCE);
        assertThat(prepare(intent(Operation.CREATE, oversized, null), observation(null, VERSION)).decision()).isEqualTo(Decision.INVALID_INTENT);
        assertThat(prepare(intent(Operation.CREATE, wideId, null), observation(null, VERSION)).decision()).isEqualTo(Decision.INVALID_INTENT);
        assertThat(prepare(intent(Operation.CREATE, wideBoxId, null), observation(null, VERSION)).decision())
                .isEqualTo(Decision.OBSERVATION_MATCHED_REVIEW_ONLY);
        assertThat(prepare(intent(Operation.CREATE, source(null), 42L), observation(null, VERSION)).decision()).isEqualTo(Decision.INVALID_INTENT);
        assertThat(prepare(intent(Operation.ATTACH_EXISTING, source(null), null), observation(null, VERSION)).decision()).isEqualTo(Decision.INVALID_INTENT);
        assertThat(prepare(new Intent(Operation.CREATE, source(null), null, new UUID(0, 0), MATERIAL), observation(null, VERSION)).decision())
                .isEqualTo(Decision.INVALID_INTENT);
    }

    private static Summary partialPeers() {
        return new Summary(State.PARTIAL_NO_CONFLICT,1,1,1,"d".repeat(64));
    }

    @Test
    void peerConflictLimitsIncompleteAndMissingBlockFurtherReview() {
        for (var peers : new Summary[]{null,new Summary(State.NOT_CHECKED,null,null,null,null),
                new Summary(State.CONFLICT,1,1,2,null),new Summary(State.INCOMPLETE_CLAIMS,1,1,1,null),
                new Summary(State.LIMIT_REACHED,51,1,1,null),
                new Summary(State.PARTIAL_NO_CONFLICT,51,1,1,"d".repeat(64)),
                new Summary(State.PARTIAL_NO_CONFLICT,1,1,1,null)}) {
            var blocked = new SourceObservation(SourceState.OBSERVED,source(null),observation(42L,VERSION),peers);
            var result = ArchiveIdentityWritePreparation.prepareFromSource(Operation.ATTACH_EXISTING,42L,REF,MATERIAL,blocked);
            assertThat(result.decision()).isEqualTo(Decision.PEER_REVIEW_REQUIRED);
            assertThat(result.review()).isNull();
        }
    }

    @Test
    void peerVersionCannotBeChangedOrDroppedDuringSourceRecheck() {
        var observed = new SourceObservation(SourceState.OBSERVED,source(null),observation(42L,VERSION),partialPeers());
        var review = ArchiveIdentityWritePreparation.prepareFromSource(Operation.ATTACH_EXISTING,42L,REF,MATERIAL,observed).review();
        var changed = new SourceObservation(SourceState.OBSERVED,source(null),observation(42L,VERSION),
                new Summary(State.PARTIAL_NO_CONFLICT,1,1,1,"e".repeat(64)));
        assertThat(ArchiveIdentityWritePreparation.recheckFromSource(review,Operation.ATTACH_EXISTING,42L,REF,MATERIAL,changed))
                .isEqualTo(Decision.PEER_REVISION_CHANGED);
        var blocked = new SourceObservation(SourceState.OBSERVED,source(null),observation(42L,VERSION),
                new Summary(State.CONFLICT,1,1,2,null));
        assertThat(ArchiveIdentityWritePreparation.recheckFromSource(review,Operation.ATTACH_EXISTING,42L,REF,MATERIAL,blocked))
                .isEqualTo(Decision.PEER_REVIEW_REQUIRED);
        var request = intent(Operation.ATTACH_EXISTING,source(null),42L);
        assertThat(recheck(review,request,observation(42L,VERSION))).isEqualTo(Decision.PEER_REVIEW_REQUIRED);
        var direct = prepare(request,observation(42L,VERSION)).review();
        assertThat(ArchiveIdentityWritePreparation.recheckFromSource(direct,Operation.ATTACH_EXISTING,42L,REF,MATERIAL,observed))
                .isEqualTo(Decision.PEER_REVIEW_REQUIRED);
    }

    @Test
    void repositoryObservationPreparationAndRecheckUseThePersistedSourceTogether() {
        var observed=new SourceObservation(SourceState.OBSERVED,source(null),observation(42L,VERSION),partialPeers());
        var result=ArchiveIdentityWritePreparation.prepareFromSource(Operation.ATTACH_EXISTING,42L,REF,MATERIAL,observed);
        assertThat(result.decision()).isEqualTo(Decision.OBSERVATION_MATCHED_REVIEW_ONLY);
        assertThat(ArchiveIdentityWritePreparation.recheckFromSource(result.review(),Operation.ATTACH_EXISTING,42L,REF,MATERIAL,observed))
                .isEqualTo(Decision.OBSERVATION_MATCHED_REVIEW_ONLY);
        var changed=new SourceObservation(SourceState.OBSERVED,source(42L),observation(42L,VERSION),partialPeers());
        assertThat(ArchiveIdentityWritePreparation.recheckFromSource(result.review(),Operation.ATTACH_EXISTING,42L,REF,MATERIAL,changed))
                .isEqualTo(Decision.SOURCE_CHANGED);
        for (var unavailable : new SourceObservation[]{null,
                new SourceObservation(SourceState.MISSING,null,null,null),
                new SourceObservation(SourceState.INACTIVE,null,null,null),
                new SourceObservation(SourceState.CODE_LIMIT,null,null,null),
                new SourceObservation(SourceState.OBSERVED,null,null,null)}) {
            assertThat(ArchiveIdentityWritePreparation.prepareFromSource(Operation.ATTACH_EXISTING,42L,REF,MATERIAL,unavailable).decision())
                    .isEqualTo(Decision.SOURCE_UNAVAILABLE);
            assertThat(ArchiveIdentityWritePreparation.recheckFromSource(result.review(),Operation.ATTACH_EXISTING,42L,REF,MATERIAL,unavailable))
                    .isEqualTo(Decision.SOURCE_UNAVAILABLE);
        }
    }

    @Test
    void preparedBindingAndRawMedicalInputsDoNotEnterJsonOrDiagnosticText() throws Exception {
        var request = intent(Operation.ATTACH_EXISTING, source(null), 42L);
        var result = prepare(request, observation(42L, VERSION));
        var mapper = new ObjectMapper();
        assertThat(mapper.writeValueAsString(result)).doesNotContain("review", VERSION, SOURCE, MATERIAL, "10000001");
        assertThat(mapper.writeValueAsString(request)).doesNotContain("10000001", "20000001", SOURCE, MATERIAL, REF.toString());
        assertThat(mapper.writeValueAsString(request.source())).doesNotContain("10000001", "20000001", SOURCE);
        assertThat(result.toString() + request.toString() + request.source().toString()).doesNotContain(VERSION, SOURCE, MATERIAL, "10000001", REF.toString());
    }
}
