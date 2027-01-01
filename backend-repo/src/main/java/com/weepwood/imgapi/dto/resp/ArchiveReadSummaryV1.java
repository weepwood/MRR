package com.weepwood.imgapi.dto.resp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.weepwood.imgapi.service.ArchiveReadModel;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import java.util.Objects;

/**
 * Prospective minimal response contract. Not registered as an HTTP endpoint.
 * Projection scope is chosen by a future authorized caller, never a permission
 * check and never an authorization token. No patient header or source IDs.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ArchiveReadSummaryV1(int schemaVersion, Scope scope, Identity identity,
        Relations relations) {
    public enum Scope { IDENTITY_ONLY, RELATION_STATUS }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Identity(ArchiveReadModel.IdentityState state, String archiveId, String bah, String sjh) {
        @Override public String toString() { return "Identity[state=" + state + "]"; }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Relations(ArchiveReadModel.PatientState patientState,
            ArchiveReadModel.RegistrationState registrationState, Integer statisticsLinkedCountLowerBound,
            ArchiveReadModel.CoverageState imageState, Long activeLinkedRowCount, Long activeLinkedRowCountLowerBound,
            ArchiveReadModel.LocationState boxState, Integer boxLinkedCountLowerBound) {}

    /** Only an already authorized observation may reach this pure projection. */
    public static ArchiveReadSummaryV1 project(ArchiveReadModel.ReadView view, Scope scope) {
        Objects.requireNonNull(view);
        Objects.requireNonNull(scope);
        var identity = Objects.requireNonNull(view.identity());
        if (identity.state() != ArchiveReadModel.IdentityState.UNIQUE_OBSERVED) {
            return new ArchiveReadSummaryV1(1,scope,new Identity(identity.state(),null,null,null),null);
        }
        if (!EncounterReadIdentity.validArchiveIdText(identity.archiveId())
                || EncounterReadIdentity.read(identity.bah(),identity.sjh())==null)
            throw new IllegalArgumentException("Invalid archive summary identity");
        var projectedIdentity=new Identity(identity.state(),identity.archiveId(),identity.bah(),identity.sjh());
        if (scope==Scope.IDENTITY_ONLY) return new ArchiveReadSummaryV1(1,scope,projectedIdentity,null);
        return new ArchiveReadSummaryV1(1,scope,projectedIdentity,new Relations(
                view.patient().state(),view.registration().state(),view.registration().linkedCountLowerBound(),
                view.images().state(),view.images().activeLinkedRowCount(),view.images().activeLinkedRowCountLowerBound(),
                view.physicalLocation().state(),view.physicalLocation().linkedCountLowerBound()));
    }

    @Override public String toString() {
        return "ArchiveReadSummaryV1[scope=" + scope + ",identity=" + identity.state() + "]";
    }
}
