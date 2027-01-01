package com.weepwood.imgapi.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.weepwood.imgapi.entity.ArchiveIdentitySource;
import com.weepwood.imgapi.entity.ArchiveIdentitySource.SourceSnapshot;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.SourceObservation;
import com.weepwood.imgapi.repository.ArchiveIdentityPeerObservation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.SourceState;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.Observation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.RegistrationState;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.ReviewState;

import java.util.Objects;
import java.util.UUID;

/**
 * Internal, pure preflight contract for a future shared identity transaction.
 * No persistence, permission checks, source reads, or authority verification happen here.
 * A matching observation is NOT permission to execute. No production caller yet.
 */
public final class ArchiveIdentityWritePreparation {
    private ArchiveIdentityWritePreparation() {}

    public enum Operation { CREATE, ATTACH_EXISTING, CORRECT_IDENTITY }
    public enum Decision {
        OBSERVATION_MATCHED_REVIEW_ONLY, INVALID_INTENT, SOURCE_UNAVAILABLE, SOURCE_ALREADY_LINKED,
        SOURCE_CHANGED, IDENTITY_REVIEW_REQUIRED, TARGET_CHANGED,
        REVISION_CHANGED, MATERIAL_CHANGED, PEER_REVIEW_REQUIRED, PEER_REVISION_CHANGED, CORRECTION_REVIEW_REQUIRED
    }

    /**
     * Material metadata binds a proposed review request; does not prove material existence,
     * current authority, authenticity, or approval.
     */
    public record Intent(Operation operation, @JsonIgnore SourceSnapshot source, @JsonIgnore Long expectedArchiveId,
                         @JsonIgnore UUID materialRef, @JsonIgnore String materialSha256) {
        @Override public String toString() { return "ArchiveIdentityIntent[operation=" + operation + "]"; }
    }

    /**
     * In-memory binding only. Not a durable work order, executable command, or bearer token.
     * Do not expose via HTTP, serialization or logs.
     */
    public static final class Review {
        private final Intent intent;
        private final String observationFingerprint;
        private final String peerFingerprint;

        private Review(Intent intent, String observationFingerprint, String peerFingerprint) {
            this.intent = intent;
            this.observationFingerprint = observationFingerprint;
            this.peerFingerprint = peerFingerprint;
        }

        @Override public String toString() { return "ArchiveIdentityReview[redacted]"; }
    }

    public record Preparation(Decision decision, @JsonIgnore Review review) {}

    /**
     * Caller must obtain the observation with the exact source codes, from a trusted reader.
     * Matching only allows further review; there is no execution-ready state.
     */
    public static Preparation prepare(Intent intent, Observation observation) {
        var decision = assess(intent, observation);
        return new Preparation(decision, decision == Decision.OBSERVATION_MATCHED_REVIEW_ONLY
                ? new Review(intent, observation.revisionFingerprint(), null) : null);
    }

    /**
     * Compare against current persisted source, current identity observation and material binding.
     * Future execution must obtain these again under its common transactional fence.
     * This method cannot prove the caller has read them in a transaction.
     */
    public static Decision recheck(Review review, Intent currentIntent, Observation currentObservation) {
        if (review != null && review.peerFingerprint != null) return Decision.PEER_REVIEW_REQUIRED;
        return recheckIdentity(review,currentIntent,currentObservation);
    }

    private static Decision recheckIdentity(Review review, Intent currentIntent, Observation currentObservation) {
        if (review == null || !validIntent(currentIntent)) return Decision.INVALID_INTENT;
        if (!review.intent.source().equals(currentIntent.source())) return Decision.SOURCE_CHANGED;
        if (review.intent.operation() != currentIntent.operation()
                || !Objects.equals(review.intent.expectedArchiveId(), currentIntent.expectedArchiveId())) {
            return Decision.TARGET_CHANGED;
        }
        if (!Objects.equals(review.intent.materialRef(), currentIntent.materialRef())
                || !Objects.equals(review.intent.materialSha256(), currentIntent.materialSha256())) {
            return Decision.MATERIAL_CHANGED;
        }
        var decision = assess(currentIntent, currentObservation);
        if (decision != Decision.OBSERVATION_MATCHED_REVIEW_ONLY) return decision;
        return review.observationFingerprint.equals(currentObservation.revisionFingerprint())
                ? Decision.OBSERVATION_MATCHED_REVIEW_ONLY : Decision.REVISION_CHANGED;
    }

    /** Use only observations acquired by the internal source repository, never client data. */
    public static Preparation prepareFromSource(Operation operation, Long target, UUID materialRef,
                                                String materialSha256, SourceObservation observed) {
        if (!usableSource(observed)) return new Preparation(Decision.SOURCE_UNAVAILABLE, null);
        var intent = new Intent(operation, observed.snapshot(), target, materialRef, materialSha256);
        var decision = assess(intent, observed.identity());
        if (decision != Decision.OBSERVATION_MATCHED_REVIEW_ONLY) return new Preparation(decision,null);
        if (!reviewablePeers(observed.peers())) return new Preparation(Decision.PEER_REVIEW_REQUIRED,null);
        return new Preparation(decision,new Review(intent,observed.identity().revisionFingerprint(),
                observed.peers().fingerprint()));
    }

    public static Decision recheckFromSource(Review review, Operation operation, Long target, UUID materialRef,
                                              String materialSha256, SourceObservation observed) {
        if (!usableSource(observed)) return Decision.SOURCE_UNAVAILABLE;
        if (review == null) return Decision.INVALID_INTENT;
        if (review.peerFingerprint == null) return Decision.PEER_REVIEW_REQUIRED;
        var decision = recheckIdentity(review,new Intent(operation, observed.snapshot(), target, materialRef, materialSha256),
                observed.identity());
        if (decision != Decision.OBSERVATION_MATCHED_REVIEW_ONLY) return decision;
        if (!reviewablePeers(observed.peers())) return Decision.PEER_REVIEW_REQUIRED;
        return review.peerFingerprint.equals(observed.peers().fingerprint())
                ? Decision.OBSERVATION_MATCHED_REVIEW_ONLY : Decision.PEER_REVISION_CHANGED;
    }

    private static boolean reviewablePeers(ArchiveIdentityPeerObservation.Summary peers) {
        return peers != null && peers.state() == ArchiveIdentityPeerObservation.State.PARTIAL_NO_CONFLICT
                && boundedPeerCount(peers.statisticsCountLowerBound())
                && boundedPeerCount(peers.boxCountLowerBound())
                && boundedPeerCount(peers.patientCountLowerBound()) && digest(peers.fingerprint());
    }

    private static boolean boundedPeerCount(Integer value) {
        return value != null && value >= 0 && value < 51;
    }

    private static boolean usableSource(SourceObservation observed) {
        return observed != null && observed.state() == SourceState.OBSERVED
                && observed.snapshot() != null && observed.identity() != null;
    }

    private static Decision assess(Intent intent, Observation observation) {
        if (!validIntent(intent)) return Decision.INVALID_INTENT;
        // Corrections require old AND proposed identity observations, affected references
        // and a separate reviewed operation; never use the ordinary attach/create path.
        if (intent.operation() == Operation.CORRECT_IDENTITY) return Decision.CORRECTION_REVIEW_REQUIRED;
        if (intent.source().linkedArchiveId() != null) return Decision.SOURCE_ALREADY_LINKED;
        if (!reviewable(observation)) return Decision.IDENTITY_REVIEW_REQUIRED;
        if (intent.operation() == Operation.CREATE) {
            if (observation.reviewState() != ReviewState.CREATE_EVIDENCE_REQUIRED
                    || !"NO_MATCH".equals(observation.resolutionState())
                    || observation.observedArchiveId() != null || observation.candidateCountLowerBound() != 0) {
                return Decision.TARGET_CHANGED;
            }
        } else if (observation.reviewState() != ReviewState.EXISTING_MASTER_REVIEW
                || !"UNIQUE_MATCH".equals(observation.resolutionState())
                || observation.candidateCountLowerBound() != 1
                || !Long.toString(intent.expectedArchiveId()).equals(observation.observedArchiveId())) {
            return Decision.TARGET_CHANGED;
        }
        return Decision.OBSERVATION_MATCHED_REVIEW_ONLY;
    }

    private static boolean reviewable(Observation o) {
        return o != null && "COMPLETE".equals(o.identityState()) && o.resolverRuleVersion() == 1
                && o.registrationState() == RegistrationState.ALLOCATED
                && o.registrationCountLowerBound() != null && o.registrationCountLowerBound() > 0
                && o.latestRegistrationCountLowerBound() != null
                && o.latestRegistrationCountLowerBound() >= o.registrationCountLowerBound()
                && o.latestRegistrationCountLowerBound() < 51
                && digest(o.revisionFingerprint())
                && (o.reviewState() == ReviewState.CREATE_EVIDENCE_REQUIRED
                    || o.reviewState() == ReviewState.EXISTING_MASTER_REVIEW);
    }

    private static boolean validIntent(Intent i) {
        if (i == null || i.operation() == null || i.source() == null
                || i.materialRef() == null || i.materialRef().equals(new UUID(0, 0))
                || !digest(i.materialSha256())) return false;
        var s = i.source();
        if (!ArchiveIdentitySource.validId(s.kind(), s.sourceId())
                || (s.linkedArchiveId() != null && s.linkedArchiveId() <= 0)
                || !digest(s.sourceFingerprint())) return false;
        // Conservative prospective master storage boundary, not the 8-digit UI lookup limit.
        // Preserve original digits; the database resolver determines complete identity and conflict.
        if (s.bah() == null || !s.bah().matches("[0-9]{1,64}")
                || (s.sjh() != null && !s.sjh().matches("[0-9]{1,64}"))) return false;
        if (i.operation() == Operation.CREATE) return i.expectedArchiveId() == null;
        return i.expectedArchiveId() != null && i.expectedArchiveId() > 0;
    }

    private static boolean digest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }
}
