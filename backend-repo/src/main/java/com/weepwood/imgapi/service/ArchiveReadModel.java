package com.weepwood.imgapi.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.weepwood.imgapi.dto.resp.ArchivePatientReadResponse;
import com.weepwood.imgapi.entity.PatientReadObservation;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper.IdentityRow;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.Observation;
import com.weepwood.imgapi.utils.EncounterReadIdentity;

/**
 * Internal read composition contract, not an HTTP DTO, source confirmation or
 * authorization decision. Observations must be collected by a future authorized
 * reader under a common database snapshot. No data access or writes here.
 */
public final class ArchiveReadModel {
    private ArchiveReadModel() {}

    public enum IdentityState { NOT_OBSERVED, MASTER_NOT_FOUND, REVIEW_REQUIRED, UNIQUE_OBSERVED }
    public enum PatientState { NOT_OBSERVED, REVIEW_REQUIRED, UNLINKED, LINKED }
    // Existing archive_statistics_candidate_v1 vocabulary, plus not observed.
    public enum RegistrationState {
        NOT_OBSERVED, IDENTITY_REVIEW_REQUIRED, LIMIT_REACHED, NO_LINKED_STATISTICS,
        MULTIPLE_LINKED_SOURCES, EVIDENCE_CONFLICT, MULTIPLE_OBSERVED_SOURCES,
        INVALID_STATISTICS, SINGLE_SOURCE_CANDIDATE
    }
    public static final long IMAGE_OBSERVATION_LIMIT = 1001;
    public enum CoverageState { NOT_OBSERVED, REVIEW_REQUIRED, LINKED_ROWS_OBSERVED, LIMIT_REACHED }
    public enum LocationState { NOT_OBSERVED, REVIEW_REQUIRED, NO_LINKED_ROWS, LINKED_ROWS_OBSERVED, LIMIT_REACHED }

    public record Identity(IdentityState state, @JsonIgnore String archiveId,
                           @JsonIgnore String bah, @JsonIgnore String sjh) {
        @Override public String toString() { return "Identity[state=" + state + "]"; }
    }
    public record PatientEncounter(PatientState state, @JsonIgnore String sourceId, @JsonIgnore ArchivePatientReadResponse.Header header) {
        @Override public String toString() { return "PatientEncounter[state=" + state + "]"; }
    }
    /** A candidate row reference only; no copied registration fields or authority. */
    public record RegistrationSnapshot(RegistrationState state, @JsonIgnore String candidateStatisticsId,
                                       Integer linkedCountLowerBound) {
        @Override public String toString() { return "RegistrationSnapshot[state=" + state + "]"; }
    }
    /** Counts linked active rows, not actual files, pages, or global coverage. */
    public record ImageCoverage(CoverageState state, Long activeLinkedRowCount,
                                Long activeLinkedRowCountLowerBound) {}
    /** Bounded linked-row count only, not a confirmed box assignment or missing status. */
    public record PhysicalLocation(LocationState state, Integer linkedCountLowerBound) {}

    public record ReadView(@JsonIgnore Identity identity, @JsonIgnore PatientEncounter patient,
                           @JsonIgnore RegistrationSnapshot registration, @JsonIgnore ImageCoverage images,
                           @JsonIgnore PhysicalLocation physicalLocation) {
        @Override public String toString() {
            return "ArchiveReadView[identity=" + identity.state() + ",patient=" + patient.state()
                    + ",registration=" + registration.state() + ",images=" + images.state()
                    + ",physicalLocation=" + physicalLocation.state() + "]";
        }
    }

    // Inputs use strings for bigint references. Null input = not observed.
    // No input accepts a caller's arbitrary "authoritative" boolean.
    /** Null wrapper = not queried; both fields null = point read found no master. */
    public record MasterObservation(@JsonIgnore IdentityRow master, @JsonIgnore Observation resolution) {
        @Override public String toString() { return "MasterObservation[redacted]"; }
    }
    public record StatisticsObservation(@JsonIgnore String archiveId, String selectionState,
                                        @JsonIgnore String candidateStatisticsId, Integer linkedCountLowerBound,
                                        int ruleVersion) {
        @Override public String toString() { return "StatisticsObservation[redacted]"; }
    }
    public record ImageObservation(@JsonIgnore String archiveId, Long activeLinkedRowCountLowerBound) {
        @Override public String toString() { return "ImageObservation[redacted]"; }
    }
    public record BoxObservation(@JsonIgnore String archiveId, Integer linkedCountLowerBound) {
        @Override public String toString() { return "BoxObservation[redacted]"; }
    }

    public static ReadView compose(long requestedId, MasterObservation observedMaster,
                                   PatientReadObservation patient, StatisticsObservation statistics,
                                   ImageObservation images, BoxObservation boxes) {
        if (requestedId <= 0) throw new IllegalArgumentException("Invalid archive read target");
        String id = Long.toString(requestedId);
        if (observedMaster == null) return unavailable(IdentityState.NOT_OBSERVED);
        IdentityRow master = observedMaster.master();
        Observation observation = observedMaster.resolution();
        if (master == null && observation == null) return unavailable(IdentityState.MASTER_NOT_FOUND);
        var expected = master == null ? null : EncounterReadIdentity.read(master.bah(),master.sjh());
        if (expected == null || !Long.valueOf(requestedId).equals(master.id()) || observation == null
                || observation.resolverRuleVersion() != 1 || !"COMPLETE".equals(observation.identityState())
                || !"UNIQUE_MATCH".equals(observation.resolutionState())
                || observation.candidateCountLowerBound() != 1 || !id.equals(observation.observedArchiveId())) {
            return unavailable(IdentityState.REVIEW_REQUIRED);
        }
        // Identity resolution is an observation only. Shelf registration evidence
        // and authority for write/repair are distinct and are not inferred here.
        return new ReadView(new Identity(IdentityState.UNIQUE_OBSERVED,id,master.bah(),master.sjh()),
                patient(id,expected,patient), registration(id,statistics), images(id,images), boxes(id,boxes));
    }

    private static ReadView unavailable(IdentityState state) {
        return new ReadView(new Identity(state,null,null,null),new PatientEncounter(PatientState.NOT_OBSERVED,null,null),
                new RegistrationSnapshot(RegistrationState.NOT_OBSERVED,null,null),
                new ImageCoverage(CoverageState.NOT_OBSERVED,null,null),new PhysicalLocation(LocationState.NOT_OBSERVED,null));
    }

    private static PatientEncounter patient(String id, EncounterReadIdentity.Identity expected, PatientReadObservation observed) {
        if (observed == null) return new PatientEncounter(PatientState.NOT_OBSERVED,null,null);
        if (id.equals(observed.archiveId())) {
            var header = observed.header();
            if ("LINKED".equals(observed.state()) && header != null && validSourceId(observed.sourceId())
                    && EncounterReadIdentity.same(expected,EncounterReadIdentity.read(header.bah(),header.sjh()))) {
                return new PatientEncounter(PatientState.LINKED,observed.sourceId(),header);
            }
            if ("UNLINKED".equals(observed.state()) && header == null && observed.sourceId()==null) return new PatientEncounter(PatientState.UNLINKED,null,null);
        }
        return new PatientEncounter(PatientState.REVIEW_REQUIRED,null,null);
    }

    private static RegistrationSnapshot registration(String id, StatisticsObservation observed) {
        if (observed == null) return new RegistrationSnapshot(RegistrationState.NOT_OBSERVED,null,null);
        Integer n=observed.linkedCountLowerBound();
        if (!id.equals(observed.archiveId()) || observed.ruleVersion()!=1 || n==null || n<0 || n>51
                || observed.selectionState()==null) return invalidStatistics();
        RegistrationState state;
        try { state=RegistrationState.valueOf(observed.selectionState()); }
        catch (IllegalArgumentException unknown) { return invalidStatistics(); }
        String candidate=observed.candidateStatisticsId();
        boolean valid=switch(state) {
            case NOT_OBSERVED -> false;
            case NO_LINKED_STATISTICS -> n==0;
            case MULTIPLE_LINKED_SOURCES -> n>=2 && n<51;
            case LIMIT_REACHED -> n==1 || n==51;
            case SINGLE_SOURCE_CANDIDATE -> n==1 && validSourceId(candidate);
            case EVIDENCE_CONFLICT, MULTIPLE_OBSERVED_SOURCES, INVALID_STATISTICS -> n==1;
            case IDENTITY_REVIEW_REQUIRED -> true;
        };
        if (!valid || (state!=RegistrationState.SINGLE_SOURCE_CANDIDATE && candidate!=null)) return invalidStatistics();
        return new RegistrationSnapshot(state,candidate,n);
    }

    private static boolean validSourceId(String id) {
        return EncounterReadIdentity.validArchiveIdText(id) && Long.parseLong(id)<=Integer.MAX_VALUE;
    }

    private static RegistrationSnapshot invalidStatistics() {
        return new RegistrationSnapshot(RegistrationState.IDENTITY_REVIEW_REQUIRED,null,null);
    }

    private static ImageCoverage images(String id, ImageObservation observed) {
        if (observed==null) return new ImageCoverage(CoverageState.NOT_OBSERVED,null,null);
        Long n=observed.activeLinkedRowCountLowerBound();
        if (!id.equals(observed.archiveId()) || n==null || n<0 || n>IMAGE_OBSERVATION_LIMIT)
            return new ImageCoverage(CoverageState.REVIEW_REQUIRED,null,null);
        if (n==IMAGE_OBSERVATION_LIMIT) return new ImageCoverage(CoverageState.LIMIT_REACHED,null,n);
        return new ImageCoverage(CoverageState.LINKED_ROWS_OBSERVED,n,n);
    }

    private static PhysicalLocation boxes(String id, BoxObservation observed) {
        if (observed==null) return new PhysicalLocation(LocationState.NOT_OBSERVED,null);
        Integer n=observed.linkedCountLowerBound();
        if (!id.equals(observed.archiveId()) || n==null || n<0 || n>51) return new PhysicalLocation(LocationState.REVIEW_REQUIRED,null);
        return new PhysicalLocation(n==51 ? LocationState.LIMIT_REACHED
                : n==0 ? LocationState.NO_LINKED_ROWS : LocationState.LINKED_ROWS_OBSERVED,n);
    }
}
