package com.zjcxph.imgapi.service.impl;

import com.zjcxph.imgapi.dto.resp.IdCardArchiveSearchResponse;
import com.zjcxph.imgapi.entity.Patient;
import com.zjcxph.imgapi.mapper.SearchMapper;
import com.zjcxph.imgapi.service.SearchService;
import com.zjcxph.imgapi.utils.MedicalRecordCodeUtils;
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
        return searchMapper.findBAHByIDCard(id);
    }

    @Override
    public List<IdCardArchiveSearchResponse.ArchiveCase> getArchiveCasesByID(String idCard) {
        return searchMapper.findArchiveSourcesByIdCard(idCard).stream().map(patient -> {
            String bah = MedicalRecordCodeUtils.normalizeOrEmpty(patient.getBah());
            String bahKey = MedicalRecordCodeUtils.toSearchTerm(bah);
            String shelfKey = MedicalRecordCodeUtils.toSearchTerm(patient.getSjh());
            String masterBah = MedicalRecordCodeUtils.normalizeOrEmpty(patient.getMasterBah());
            String masterSjh = MedicalRecordCodeUtils.normalizeOrEmpty(patient.getMasterSjh());
            String masterShelfKey = MedicalRecordCodeUtils.toSearchTerm(masterSjh);
            boolean high = MedicalRecordCodeUtils.requiresSjhForBah(bah);
            boolean validBah = bahKey.matches("[1-9][0-9]{0,7}");
            boolean linked = patient.getArchiveId() != null && validBah
                    && bahKey.equals(MedicalRecordCodeUtils.toSearchTerm(masterBah))
                    && (high ? positiveShelf(shelfKey) && shelfKey.equals(masterShelfKey)
                             : (shelfKey.isEmpty() || shelfKey.equals(bahKey))
                               && (masterShelfKey.isEmpty() || masterShelfKey.equals(bahKey)));
            // No scan expansion; even a supplied source shelf is not an independently verified link.
            boolean legacyLow = patient.getArchiveId() == null && validBah && !high
                    && (shelfKey.isEmpty() || shelfKey.equals(bahKey));
            var result = toArchiveCase(patient, linked ? masterBah : bah,
                    linked ? masterSjh : MedicalRecordCodeUtils.normalizeOrEmpty(patient.getSjh()));
            result.setRelationState(linked ? "LINKED" : legacyLow ? "LEGACY_LOW" : "REVIEW_REQUIRED");
            if (linked) result.setArchiveId(patient.getArchiveId().toString());
            return result;
        }).toList();
    }

    private static boolean positiveShelf(String key) {
        return key.matches("[1-9][0-9]{0,7}");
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
