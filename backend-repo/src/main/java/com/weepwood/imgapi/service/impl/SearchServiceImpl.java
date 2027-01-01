package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.resp.IdCardArchiveSearchResponse;
import com.weepwood.imgapi.dto.resp.ArchivePatientReadResponse;
import com.weepwood.imgapi.entity.PatientArchiveSource;
import com.weepwood.imgapi.entity.PatientReadObservation;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.SearchService;
import com.weepwood.imgapi.service.ExactPatientLookup;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SearchServiceImpl implements SearchService {

    private final SearchMapper searchMapper;

    public SearchServiceImpl(SearchMapper searchMapper) {
        this.searchMapper = searchMapper;
    }

    @Override
    public List<Patient> getBAHByID(String id) {
        return ExactPatientLookup.find(searchMapper, id);
    }

    @Override
    public List<IdCardArchiveSearchResponse.ArchiveCase> getArchiveCasesByID(String idCard) {
        return ExactPatientLookup.findArchiveSources(searchMapper, idCard).stream().map(patient -> {
            String bah = MedicalRecordCodeUtils.normalizeOrEmpty(patient.getBah());
            var sourceIdentity = EncounterReadIdentity.read(patient.getBah(), patient.getSjh());
            boolean linked = hasConsistentLink(patient);
            boolean legacyLow = patient.getArchiveId() == null && sourceIdentity != null && !sourceIdentity.high();
            var result = toArchiveCase(patient, linked ? MedicalRecordCodeUtils.normalizeOrEmpty(patient.getMasterBah()) : bah,
                    linked ? MedicalRecordCodeUtils.normalizeOrEmpty(patient.getMasterSjh()) : MedicalRecordCodeUtils.normalizeOrEmpty(patient.getSjh()));
            result.setRelationState(linked ? "LINKED" : legacyLow ? "LEGACY_LOW" : "REVIEW_REQUIRED");
            if (linked) result.setArchiveId(patient.getArchiveId().toString());
            return result;
        }).toList();
    }

    private static boolean hasConsistentLink(PatientArchiveSource patient) {
        return EncounterReadIdentity.validArchiveId(patient.getArchiveId())
                && EncounterReadIdentity.same(
                        EncounterReadIdentity.read(patient.getBah(), patient.getSjh()),
                        EncounterReadIdentity.read(patient.getMasterBah(), patient.getMasterSjh()));
    }

    @Override
    public ArchivePatientReadResponse getPatientByArchive(long archiveId,String bah,String sjh) {
        var observed=observePatientByArchive(archiveId,bah,sjh);
        return new ArchivePatientReadResponse(observed.archiveId(),observed.state(),observed.header());
    }

    @Override
    public PatientReadObservation observePatientByArchive(long archiveId,String bah,String sjh) {
        String id=Long.toString(archiveId);
        var requested = EncounterReadIdentity.read(bah, sjh);
        if (!EncounterReadIdentity.validArchiveId(archiveId) || requested == null) {
            return new PatientReadObservation(id,"REVIEW_REQUIRED",null,null);
        }
        var rows = searchMapper.observeArchivePatient(archiveId);
        if (rows == null || rows.size() != 1 || rows.getFirst()==null) return new PatientReadObservation(id, "REVIEW_REQUIRED", null,null);
        var observed = rows.getFirst();
        var master = EncounterReadIdentity.read(observed.getMasterBah(), observed.getMasterSjh());
        // M1 and the optional patient row come from the same PostgreSQL statement snapshot.
        // An ambiguous or unrecognized resolution must never look like an unlinked master.
        if (!Long.valueOf(archiveId).equals(observed.getMasterId())
                || !EncounterReadIdentity.same(requested, master)
                || !Long.valueOf(archiveId).equals(observed.getResolvedArchiveId())
                || !"UNIQUE_MATCH".equals(observed.getResolutionState())
                || !Integer.valueOf(1).equals(observed.getCandidateCountLowerBound())
                || !Integer.valueOf(1).equals(observed.getRuleVersion())) {
            return new PatientReadObservation(id, "REVIEW_REQUIRED", null,null);
        }
        if (observed.getPatientId() == null && observed.getPatientArchiveId() == null) {
            // A LEFT JOIN with no patient has no patient-side payload at all.
            boolean empty = observed.getPatientBah()==null && observed.getPatientSjh()==null
                    && observed.getName()==null && observed.getDepartment()==null
                    && observed.getAdmissionTime()==null;
            return new PatientReadObservation(id, empty ? "UNLINKED" : "REVIEW_REQUIRED", null,null);
        }
        if (observed.getPatientId() == null || observed.getPatientId() <= 0
                || !Long.valueOf(archiveId).equals(observed.getPatientArchiveId())
                || !EncounterReadIdentity.same(master,
                        EncounterReadIdentity.read(observed.getPatientBah(), observed.getPatientSjh()))) {
            return new PatientReadObservation(id, "REVIEW_REQUIRED", null,null);
        }
        return new PatientReadObservation(id, "LINKED", observed.getPatientId().toString(), new ArchivePatientReadResponse.Header(
                master.bah(), master.sjh(), observed.getName(), observed.getDepartment(), observed.getAdmissionTime()));
    }

    @Override
    public List<Patient> getPatientByBah(String bah) {
        return searchMapper.findPatientByBah(
                MedicalRecordCodeUtils.normalizeOrEmpty(bah),
                MedicalRecordCodeUtils.toSearchTerm(bah)
        );
    }

    private IdCardArchiveSearchResponse.ArchiveCase toArchiveCase(Patient patient, String bah, String sjh) {
        return new IdCardArchiveSearchResponse.ArchiveCase(
                patient.getId(),
                bah,
                sjh,
                patient.getName(),
                patient.getRuyuan(),
                patient.getAdmissiontime(),
                patient.getDepartment(),
                patient.getBingqu(),
                patient.getChuangwei()
        );
    }
}
